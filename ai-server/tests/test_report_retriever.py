"""보고서 RAG: 전문 지식 검색 모듈(app/report_retriever.py) 시험.

기존 자동화 시험에는 이 모듈을 직접 보는 시험이 없었다(test_report_rag_rules.py는 embed_texts를
막는 용도로만 import). 여기서 확인하는 것:

1. 전문 지식 JSON 구조·중복 ID 검증(load_context_knowledge) + 실제 control_context.json 구조
2. 전문 지식 벡터 생성(build_context_vectors)·저장·로딩, 원본 해시·모델·차원·ID 불일치
3. 검색 쿼리 벡터 저장·로딩, 검색 문장 변경 감지
4. 잘못된 벡터 원소: 문자열·null·bool·중첩 배열·NaN·무한대·과도하게 큰 정수·0벡터
5. 필수 전문 지식 검색과 근거 추출, 지표 누락·0값 처리
6. 의미 검색 유사도 정렬·top_k, 필수 검색과 병합·중복 제거·필수 보존, 원본 입력 불변
7. 실제 저장된 벡터로 통합 검색(retrieve_control_context), 그동안 임베딩 API 미호출

실제 report_knowledge 파일은 읽기만 하고, 쓰는 시험은 모두 tmp_path의 임시 파일을 쓴다.
실제 OpenAI는 부르지 않는다.
"""
import asyncio
import hashlib
import json
import math
from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from openai.types import CreateEmbeddingResponse, Embedding
from openai.types.create_embedding_response import Usage

import app.report_embeddings as report_embeddings
import app.report_retriever as rr
from app.interpretation_rules import KNOWLEDGE_DIR
from app.report_embeddings import EMBEDDING_MODEL
from tests.test_report_rag_rules import nested_summary

DIM = 1536
REAL_FILES = ["control.json", "control_context.json", "control_vectors.json", "control_query_vector.json"]
REAL_IDS = ["CONTROL_CONTEXT_001", "CONTROL_CONTEXT_002", "CONTROL_CONTEXT_003"]


def real_hashes() -> dict:
    return {name: hashlib.sha256((KNOWLEDGE_DIR / name).read_bytes()).hexdigest() for name in REAL_FILES}


REAL_HASHES_AT_IMPORT = real_hashes()


def entry(knowledge_id: str, step: int, paths: list[str], **extra) -> dict:
    data = {
        "knowledge_id": knowledge_id,
        "step": step,
        "indicator": knowledge_id.split("_")[-1],
        "related_paths": paths,
        "description": f"{knowledge_id} 설명",
        "report_guidance": [f"{knowledge_id} 지침 1", f"{knowledge_id} 지침 2"],
        "limitations": [f"{knowledge_id} 제한"],
        "source": {"title": "가상 출처", "printed_pages": [1]},
        "clinical_review_status": "pending",
    }
    data.update(extra)
    return data


def knowledge(*entries) -> dict:
    return {
        "schema_version": "1.0",
        "cluster": "control",
        "cluster_name": "통제와 스트레스 내성",
        "knowledge_type": "interpretation_context",
        "entries": list(entries) or [entry("K_A", 2, ["core.EA"]), entry("K_B", 3, ["core.L"])],
    }


def unit(i: int, dim: int = DIM) -> list[float]:
    """i번째 축 방향 단위 벡터(서로 직교)."""
    v = [0.0] * dim
    v[i] = 1.0
    return v


def write_json(path: Path, data, **kw) -> Path:
    path.write_text(json.dumps(data, ensure_ascii=False, **kw), encoding="utf-8")
    return path


# ---- 1. 전문 지식 JSON 구조 ----

def test_real_context_knowledge_structure():
    k = rr.load_control_context()
    ids = [e["knowledge_id"] for e in k["entries"]]
    assert ids == REAL_IDS and len(set(ids)) == len(ids)
    for e in k["entries"]:
        # 임베딩 문장·필수 검색·보고서 전달에 쓰는 칸이 모두 있다
        assert type(e["step"]) is int
        assert e["related_paths"] and all(isinstance(p, str) and p for p in e["related_paths"])
        for key in ("indicator", "description"):
            assert isinstance(e[key], str) and e[key].strip()
        for key in ("report_guidance", "limitations"):
            assert e[key] and all(isinstance(x, str) and x.strip() for x in e[key])
        assert e["source"]["title"]
        assert e["clinical_review_status"] == "pending"


def bad_knowledge_cases():
    good = knowledge()
    cases = {}

    def case(name, mutate):
        data = deepcopy(good)
        result = mutate(data)
        cases[name] = data if result is None else result

    case("not-object", lambda d: [d])
    case("schema-missing", lambda d: d.pop("schema_version") and None)
    case("schema-2.0", lambda d: d.update(schema_version="2.0"))
    case("schema-number", lambda d: d.update(schema_version=1.0))
    case("type-rules", lambda d: d.update(knowledge_type="interpretation_rules"))
    case("type-missing", lambda d: d.pop("knowledge_type") and None)
    case("entries-missing", lambda d: d.pop("entries") and None)
    case("entries-empty", lambda d: d.update(entries=[]))
    case("entries-object", lambda d: d.update(entries={"K_A": {}}))
    case("entry-not-object", lambda d: d["entries"].append("K_C"))
    case("id-missing", lambda d: d["entries"][0].pop("knowledge_id") and None)
    case("id-empty", lambda d: d["entries"][0].update(knowledge_id=""))
    case("id-blank", lambda d: d["entries"][0].update(knowledge_id="  "))
    case("id-number", lambda d: d["entries"][0].update(knowledge_id=1))
    case("id-duplicate", lambda d: d["entries"].append(entry("K_A", 9, ["core.R"])))
    return cases


BAD_KNOWLEDGE = bad_knowledge_cases()


@pytest.mark.parametrize("name", list(BAD_KNOWLEDGE))
def test_invalid_context_knowledge_rejected(tmp_path, name):
    path = write_json(tmp_path / "ctx.json", BAD_KNOWLEDGE[name])
    with pytest.raises(ValueError) as caught:
        rr.load_context_knowledge(path)
    if name == "id-duplicate":
        assert "중복된 전문 지식 ID: K_A" in str(caught.value)


def test_context_knowledge_broken_json_and_missing_file(tmp_path):
    broken = tmp_path / "broken.json"
    broken.write_text('{"schema_version": "1.0", "entries": [', encoding="utf-8")
    with pytest.raises(json.JSONDecodeError):
        rr.load_context_knowledge(broken)
    with pytest.raises(FileNotFoundError):
        rr.load_context_knowledge(tmp_path / "없음.json")


# ---- 2. 전문 지식 벡터 생성·저장·로딩 ----

def embedding_client(vectors: list[list[float]]):
    resp = CreateEmbeddingResponse(
        data=[Embedding(embedding=v, index=i, object="embedding") for i, v in enumerate(vectors)],
        model=EMBEDDING_MODEL, object="list", usage=Usage(prompt_tokens=1, total_tokens=1))
    return SimpleNamespace(embeddings=SimpleNamespace(create=AsyncMock(return_value=resp)))


def test_build_embedding_text_contains_all_parts_in_order():
    e = entry("K_A", 2, ["core.EA", "core.Adj D"])
    assert rr.build_embedding_text(e) == "\n".join([
        "지표: A", "관련 지표: core.EA, core.Adj D", "설명: K_A 설명",
        "보고서 작성 지침:", "K_A 지침 1", "K_A 지침 2", "해석 시 주의사항:", "K_A 제한"])


def test_build_context_vectors_maps_ids_in_one_request():
    k = knowledge()
    before = deepcopy(k)
    client = embedding_client([unit(0, 4), unit(1, 4)])
    got = asyncio.run(rr.build_context_vectors(client, k))
    assert got == {"K_A": unit(0, 4), "K_B": unit(1, 4)}
    client.embeddings.create.assert_awaited_once_with(
        model=EMBEDDING_MODEL, input=[rr.build_embedding_text(e) for e in k["entries"]])
    assert k == before


def test_build_context_vectors_rejects_short_response():
    client = embedding_client([unit(0, 4)])  # 항목 2개인데 벡터 1개
    with pytest.raises(ValueError):
        asyncio.run(rr.build_context_vectors(client, knowledge()))


def test_context_vectors_save_load_round_trip(tmp_path):
    k = knowledge()
    vectors = {"K_A": unit(0), "K_B": [0.5] * DIM}
    path = tmp_path / "vectors.json"
    rr.save_context_vectors(k, vectors, path)
    saved = json.loads(path.read_text(encoding="utf-8"))
    assert {key: saved[key] for key in ("schema_version", "embedding_model", "dimension", "source_hash")} == {
        "schema_version": "1.0", "embedding_model": "text-embedding-3-small", "dimension": DIM,
        "source_hash": rr.calculate_source_hash(k)}
    assert rr.load_context_vectors(k, path) == vectors


def test_source_hash_ignores_key_order_but_detects_content_change():
    k = knowledge()
    reordered = dict(reversed(list(k.items())))
    assert rr.calculate_source_hash(reordered) == rr.calculate_source_hash(k)
    changed = deepcopy(k)
    changed["entries"][0]["limitations"].append("추가 제한")
    assert rr.calculate_source_hash(changed) != rr.calculate_source_hash(k)


def test_real_vectors_match_real_knowledge_hash():
    k = rr.load_control_context()
    data = json.loads((KNOWLEDGE_DIR / "control_vectors.json").read_text(encoding="utf-8"))
    assert data["source_hash"] == rr.calculate_source_hash(k)
    vectors = rr.load_context_vectors(k, KNOWLEDGE_DIR / "control_vectors.json")
    assert sorted(vectors) == REAL_IDS and all(len(v) == DIM for v in vectors.values())


def saved_vectors(tmp_path, k) -> tuple[Path, dict]:
    path = tmp_path / "vectors.json"
    rr.save_context_vectors(k, {"K_A": unit(0), "K_B": unit(1)}, path)
    return path, json.loads(path.read_text(encoding="utf-8"))


# 벡터 원소 오류(문서 문자열 그대로 써서 NaN·Infinity·큰 정수를 JSON 원문으로 넣는다)
BAD_ELEMENTS = {
    "str": '"0.1"',
    "null": "null",
    "true": "true",
    "false": "false",
    "nested-list": "[0.1]",
    "object": '{"v": 1}',
    "nan": "NaN",
    "inf": "Infinity",
    "-inf": "-Infinity",
    "huge-int": "1" + "0" * 400,
    "huge-neg-int": "-1" + "0" * 400,
}
NOT_NUMBER = {"str", "null", "true", "false", "nested-list", "object"}


def vector_json_with(element_text: str, position: int = 7) -> str:
    items = ["0.0"] * DIM
    items[0] = "1.0"  # 0벡터가 아니게
    items[position] = element_text
    return "[" + ", ".join(items) + "]"


@pytest.mark.parametrize("bad", list(BAD_ELEMENTS))
def test_context_vector_bad_element_rejected(tmp_path, bad):
    k = knowledge()
    path, data = saved_vectors(tmp_path, k)
    text = json.dumps({**data, "vectors": {"K_A": "__A__", "K_B": data["vectors"]["K_B"]}}, ensure_ascii=False)
    path.write_text(text.replace('"__A__"', vector_json_with(BAD_ELEMENTS[bad])), encoding="utf-8")
    with pytest.raises(ValueError, match="숫자여야" if bad in NOT_NUMBER else "유한한 숫자"):
        rr.load_context_vectors(k, path)


def vectors_cases():

    return {
        "not-object": (lambda d, k: [d], "벡터 데이터는 JSON 객체"),
        "schema": (lambda d, k: d.update(schema_version="0.9"), "스키마 버전"),
        "model": (lambda d, k: d.update(embedding_model="text-embedding-3-large"), "임베딩 모델"),
        "model-missing": (lambda d, k: d.pop("embedding_model") and None, "임베딩 모델"),
        "dimension-3072": (lambda d, k: d.update(dimension=3072), "차원 정보"),
        "dimension-str": (lambda d, k: d.update(dimension="1536"), "차원 정보"),
        "hash-changed-knowledge": (lambda d, k: k["entries"][0].update(description="바뀐 설명"), "재생성"),
        "hash-field": (lambda d, k: d.update(source_hash="0" * 64), "재생성"),
        "vectors-list": (lambda d, k: d.update(vectors=[unit(0), unit(1)]), "벡터 데이터"),
        "id-missing": (lambda d, k: d["vectors"].pop("K_B") and None, "ID"),
        "id-extra": (lambda d, k: d["vectors"].update(K_C=unit(2)), "ID"),
        "id-renamed": (lambda d, k: d["vectors"].update(K_X=d["vectors"].pop("K_B")), "ID"),
        "vector-not-list": (lambda d, k: d["vectors"].update(K_A="1,0"), "차원"),
        "vector-short": (lambda d, k: d["vectors"].update(K_A=unit(0, DIM - 1)), "차원"),
        "vector-long": (lambda d, k: d["vectors"].update(K_A=unit(0, DIM + 1)), "차원"),
        "vector-empty": (lambda d, k: d["vectors"].update(K_A=[]), "차원"),
        "zero-vector": (lambda d, k: d["vectors"].update(K_B=[0.0] * DIM), "크기가 0"),
        "zero-int-vector": (lambda d, k: d["vectors"].update(K_B=[0] * DIM), "크기가 0"),
    }


VECTOR_CASES = vectors_cases()


@pytest.mark.parametrize("name", list(VECTOR_CASES))
def test_context_vectors_mismatch_rejected(tmp_path, name):
    k = knowledge()
    path, data = saved_vectors(tmp_path, k)
    mutate, message = VECTOR_CASES[name]
    result = mutate(data, k)
    write_json(path, data if result is None else result)
    with pytest.raises(ValueError, match=message):
        rr.load_context_vectors(k, path)


def test_invalid_vectors_rejected_at_save_and_load(tmp_path):
    """save_context_vectors가 저장 전 검사를 하도록 바뀌었다(이전 이름: test_invalid_vectors_can_be_saved_but_never_loaded).
    잘못된 벡터는 저장 단계에서 막히고 파일이 생기지 않으며, 파일에 직접 써도 로딩에서 막힌다.
    저장 검사 세부 케이스는 test_report_rag_fixes.py 2절."""
    k = knowledge()
    path = tmp_path / "vectors.json"
    with pytest.raises(ValueError, match="유한한 숫자"):
        rr.save_context_vectors(k, {"K_A": [math.nan] * DIM, "K_B": unit(1)}, path)
    assert not path.exists()
    write_json(path, {"schema_version": "1.0", "embedding_model": EMBEDDING_MODEL, "dimension": DIM,
                      "source_hash": rr.calculate_source_hash(k), "vectors": {"K_A": [math.nan] * DIM, "K_B": unit(1)}})
    with pytest.raises(ValueError, match="유한한 숫자"):
        rr.load_context_vectors(k, path)


# ---- 3. 검색 쿼리 벡터 ----

QUERY = rr.build_query_text("통제와 스트레스 내성", ["대처 방식"])


def test_query_text_format_and_blank_rejected():
    assert rr.build_query_text("  영역 ", [" 가 ", "나"]) == "해석 영역: 영역\n검색 주제: 가, 나"
    for domain, topics in [("", ["가"]), ("  ", ["가"]), ("영역", []), ("영역", ["가", " "])]:
        with pytest.raises(ValueError, match="비어 있습니다"):
            rr.build_query_text(domain, topics)


def test_real_query_vector_matches_current_query_text():
    """검색 문장 코드가 바뀌면 저장된 쿼리 벡터와 달라져야 한다: 지금은 일치한다."""
    stored = json.loads((KNOWLEDGE_DIR / "control_query_vector.json").read_text(encoding="utf-8"))
    assert stored["query_text"] == rr.build_control_query_text()
    vector = rr.load_query_vector(rr.build_control_query_text(), KNOWLEDGE_DIR / "control_query_vector.json")
    assert len(vector) == DIM


def test_query_vector_save_load_round_trip(tmp_path):
    path = tmp_path / "query.json"
    vector = [0.25] * DIM
    rr.save_query_vector(QUERY, vector, path)
    saved = json.loads(path.read_text(encoding="utf-8"))
    assert {k: saved[k] for k in ("schema_version", "embedding_model", "dimension", "query_text")} == {
        "schema_version": "1.0", "embedding_model": EMBEDDING_MODEL, "dimension": DIM, "query_text": QUERY}
    assert rr.load_query_vector(QUERY, path) == vector


@pytest.mark.parametrize("query, vector, message", [
    ("", unit(0), "검색 문장이 비어"),
    ("  \n", unit(0), "검색 문장이 비어"),
    (QUERY, unit(0, DIM - 1), "검색 벡터 차원"),
    (QUERY, [], "검색 벡터 차원"),
    (QUERY, tuple(unit(0)), "검색 벡터 차원"),
    (QUERY, [True] + [0.0] * (DIM - 1), "숫자여야"),
    (QUERY, [1.0, "0.5"] + [0.0] * (DIM - 2), "숫자여야"),
    (QUERY, [1.0, None] + [0.0] * (DIM - 2), "숫자여야"),
    (QUERY, [1.0, math.nan] + [0.0] * (DIM - 2), "유한한 숫자"),
    (QUERY, [1.0, math.inf] + [0.0] * (DIM - 2), "유한한 숫자"),
    (QUERY, [1.0, -math.inf] + [0.0] * (DIM - 2), "유한한 숫자"),
    (QUERY, [1.0, 10 ** 400] + [0.0] * (DIM - 2), "유한한 숫자"),
    (QUERY, [0.0] * DIM, "크기가 0"),
], ids=["blank", "blank-newline", "short", "empty", "tuple", "bool", "str", "none", "nan", "inf", "-inf",
        "huge-int", "zero"])
def test_save_query_vector_rejects_without_writing(tmp_path, query, vector, message):
    path = tmp_path / "query.json"
    with pytest.raises(ValueError, match=message):
        rr.save_query_vector(query, vector, path)
    assert not path.exists()


QUERY_CASES = {
    "not-object": (lambda d: [d], "검색 벡터 데이터는 JSON 객체"),
    "schema": (lambda d: d.update(schema_version="2.0"), "스키마 버전"),
    "model": (lambda d: d.update(embedding_model="text-embedding-ada-002"), "임베딩 모델"),
    "dimension": (lambda d: d.update(dimension=768), "차원 정보"),
    "query-changed": (lambda d: d.update(query_text=QUERY + " "), "검색 문장이 변경"),
    "query-missing": (lambda d: d.pop("query_text") and None, "검색 문장이 변경"),
    "vector-missing": (lambda d: d.pop("vector") and None, "검색 벡터 차원"),
    "vector-short": (lambda d: d.update(vector=unit(0, 10)), "검색 벡터 차원"),
    "vector-object": (lambda d: d.update(vector={"0": 1.0}), "검색 벡터 차원"),
    "zero": (lambda d: d.update(vector=[0] * DIM), "크기가 0"),
}


@pytest.mark.parametrize("name", list(QUERY_CASES))
def test_load_query_vector_mismatch_rejected(tmp_path, name):
    path = tmp_path / "query.json"
    rr.save_query_vector(QUERY, unit(3), path)
    data = json.loads(path.read_text(encoding="utf-8"))
    mutate, message = QUERY_CASES[name]
    result = mutate(data)
    write_json(path, data if result is None else result)
    with pytest.raises(ValueError, match=message):
        rr.load_query_vector(QUERY, path)


@pytest.mark.parametrize("bad", list(BAD_ELEMENTS))
def test_load_query_vector_bad_element_rejected(tmp_path, bad):
    path = tmp_path / "query.json"
    rr.save_query_vector(QUERY, unit(0), path)
    data = json.loads(path.read_text(encoding="utf-8"))
    text = json.dumps({**data, "vector": "__V__"}, ensure_ascii=False)
    path.write_text(text.replace('"__V__"', vector_json_with(BAD_ELEMENTS[bad])), encoding="utf-8")
    with pytest.raises(ValueError, match="숫자여야" if bad in NOT_NUMBER else "유한한 숫자"):
        rr.load_query_vector(QUERY, path)


def test_load_query_vector_blank_query_rejected_before_reading(tmp_path):
    with pytest.raises(ValueError, match="검색 문장이 비어"):
        rr.load_query_vector(" ", tmp_path / "없는 파일.json")


# ---- 5. 필수 전문 지식 검색과 근거 추출 ----

def test_required_context_extracts_original_values_and_types():
    summary = nested_summary("-1", 3)
    results = rr.retrieve_required_context(summary, rr.load_control_context())
    assert [r["knowledge_id"] for r in results] == REAL_IDS  # step 2, 3, 3(원래 순서 유지)
    first = results[0]
    assert first["evidence"] == {"core.EA": "5.5", "core.Adj D": "-1", "core.Adj es": 5,
                                 "core.EB": {"right": "2.5", "left": "3"}, "core.L": 0.88}
    assert type(first["evidence"]["core.Adj es"]) is int and type(first["evidence"]["core.L"]) is float
    assert first["unavailable_indicators"] == [] and first["retrieval_method"] == "required_context"
    second = results[1]
    assert second["evidence"]["core.EB.left"] == "3" and second["evidence"]["core.EB.right"] == "2.5"
    # 원래 전문 지식 칸(출처·제한·검토 상태)은 그대로 실린다
    for r, e in zip(results, rr.load_control_context()["entries"]):
        for key in ("source", "limitations", "report_guidance", "clinical_review_status", "related_paths"):
            assert r[key] == e[key]


@pytest.mark.parametrize("zero", [0, 0.0, "0", "0.0", False, ""], ids=repr)
def test_required_context_keeps_zero_like_values_as_evidence(zero):
    summary = {"core": {"EA": zero, "L": 1}}
    k = knowledge(entry("K_A", 1, ["core.EA", "core.L"]))
    [r] = rr.retrieve_required_context(summary, k)
    assert r["evidence"] == {"core.EA": zero, "core.L": 1}
    assert type(r["evidence"]["core.EA"]) is type(zero)
    assert r["unavailable_indicators"] == []


@pytest.mark.parametrize("summary", [
    {},
    {"core": {}},
    {"core": None},
    {"core": "EA=5"},
    {"core": [{"EA": 5}]},
    {"core": {"EA": None}},          # 값 null은 누락으로 취급
    {"core": {"ea": 5}},             # 대소문자 다른 키
    {"core.EA": 5},                  # 평평한 옛 키는 쓰지 않는다
], ids=["empty", "core-empty", "core-null", "core-str", "core-list", "value-null", "case", "flat-key"])
def test_required_context_missing_indicator_goes_to_unavailable(summary):
    k = knowledge(entry("K_A", 1, ["core.EA"]))
    [r] = rr.retrieve_required_context(summary, k)
    assert r["evidence"] == {} and r["unavailable_indicators"] == ["core.EA"]


def test_required_context_partial_missing_keeps_order():
    k = knowledge(entry("K_A", 1, ["core.R", "core.EA", "core.L", "core.X"]))
    [r] = rr.retrieve_required_context({"core": {"R": 0, "L": 0.5}}, k)
    assert list(r["evidence"]) == ["core.R", "core.L"]
    assert r["unavailable_indicators"] == ["core.EA", "core.X"]


def test_required_context_sorted_by_step_and_inputs_unchanged():
    k = knowledge(entry("K_C", 5, ["core.R"]), entry("K_A", 1, ["core.R"]), entry("K_B", 5, ["core.R"]))
    summary = {"core": {"R": 3}}
    k_before, s_before = deepcopy(k), deepcopy(summary)
    results = rr.retrieve_required_context(summary, k)
    assert [r["knowledge_id"] for r in results] == ["K_A", "K_C", "K_B"]  # 같은 step은 원래 순서
    results[0]["evidence"]["core.R"] = 999
    results[0]["unavailable_indicators"].append("x")
    assert k == k_before and summary == s_before
    assert "evidence" not in k["entries"][0]


# ---- 6. 의미 검색·병합 ----

THREE = knowledge(entry("K_A", 2, ["core.EA"]), entry("K_B", 3, ["core.L"]), entry("K_C", 4, ["core.R"]))
QV = [1.0, 0.0, 0.0]
VECTORS3 = {"K_A": [0.2, 1.0, 0.0], "K_B": [1.0, 0.1, 0.0], "K_C": [1.0, 0.5, 0.5]}


def expected_similarity(a, b):
    dot = sum(x * y for x, y in zip(a, b))
    return dot / (math.sqrt(sum(x * x for x in a)) * math.sqrt(sum(y * y for y in b)))


@pytest.mark.parametrize("top_k, ids", [(1, ["K_B"]), (2, ["K_B", "K_C"]), (3, ["K_B", "K_C", "K_A"]),
                                        (10, ["K_B", "K_C", "K_A"])])
def test_semantic_context_sorted_by_similarity_with_top_k(top_k, ids):
    results = rr.retrieve_semantic_context(QV, THREE, VECTORS3, top_k)
    assert [r["knowledge_id"] for r in results] == ids
    sims = [r["similarity"] for r in results]
    assert sims == sorted(sims, reverse=True)
    for r in results:
        assert r["similarity"] == pytest.approx(expected_similarity(QV, VECTORS3[r["knowledge_id"]]))
        assert r["retrieval_method"] == "semantic_context" and "evidence" not in r


def test_semantic_context_default_top_k_is_3():
    four = knowledge(*THREE["entries"], entry("K_D", 5, ["core.D"]))
    vectors = {**VECTORS3, "K_D": [0.0, 0.0, 1.0]}
    assert len(rr.retrieve_semantic_context(QV, four, vectors)) == 3


@pytest.mark.parametrize("top_k", [0, -1, 1.5, 2.0, True, "2", None])
def test_semantic_context_invalid_top_k(top_k):
    with pytest.raises(ValueError, match="top_k"):
        rr.retrieve_semantic_context(QV, THREE, VECTORS3, top_k)


@pytest.mark.parametrize("query, vectors, message", [
    (QV, {"K_A": VECTORS3["K_A"], "K_B": VECTORS3["K_B"]}, "ID"),
    (QV, {**VECTORS3, "K_X": QV}, "ID"),
    ([0.0, 0.0, 0.0], VECTORS3, "크기가 0"),
    ([1.0, 0.0], VECTORS3, "차원"),
    ([], VECTORS3, "비어"),
    (QV, {**VECTORS3, "K_C": [0.0, 0.0, 0.0]}, "크기가 0"),
], ids=["id-missing", "id-extra", "zero-query", "dim-mismatch", "empty-query", "zero-entry"])
def test_semantic_context_invalid_vectors(query, vectors, message):
    with pytest.raises(ValueError, match=message):
        rr.retrieve_semantic_context(query, THREE, vectors)


def test_semantic_context_does_not_modify_inputs():
    k, v, q = deepcopy(THREE), deepcopy(VECTORS3), list(QV)
    results = rr.retrieve_semantic_context(q, k, v, 3)
    results[0]["limitations"] = []
    assert (k, v, q) == (THREE, VECTORS3, QV)


def required_for(k, summary):
    return rr.retrieve_required_context(summary, k)


def test_merge_overlap_becomes_hybrid_and_keeps_required_fields():
    summary = {"core": {"EA": "5.5", "L": 0.88, "R": 15}}
    required = required_for(THREE, summary)
    semantic = rr.retrieve_semantic_context(QV, THREE, VECTORS3, 1)  # K_B만
    merged = rr.merge_context_results(required, semantic)
    assert [r["knowledge_id"] for r in merged] == ["K_A", "K_B", "K_C"]  # 중복 없음, step 순
    by_id = {r["knowledge_id"]: r for r in merged}
    assert by_id["K_B"]["retrieval_method"] == "hybrid_context"
    assert by_id["K_B"]["similarity"] == semantic[0]["similarity"]
    assert by_id["K_B"]["evidence"] == {"core.L": 0.88}  # 필수 검색 근거를 잃지 않는다
    for kid in ("K_A", "K_C"):  # 의미 검색에 없어도 필수 전문 지식은 남는다
        assert by_id[kid]["retrieval_method"] == "required_context" and "similarity" not in by_id[kid]


def test_merge_semantic_only_item_is_added_once():
    k_extra = knowledge(entry("K_Z", 1, ["core.Z"]))
    semantic = rr.retrieve_semantic_context([1.0], k_extra, {"K_Z": [2.0]}, 1)
    required = required_for(THREE, {"core": {}})
    merged = rr.merge_context_results(required, semantic)
    assert [r["knowledge_id"] for r in merged] == ["K_Z", "K_A", "K_B", "K_C"]
    z = merged[0]
    assert z["retrieval_method"] == "semantic_context" and "evidence" not in z


def test_merge_all_overlap_and_empty_inputs():
    required = required_for(THREE, {"core": {"R": 1}})
    semantic = rr.retrieve_semantic_context(QV, THREE, VECTORS3, 3)
    merged = rr.merge_context_results(required, semantic)
    assert len(merged) == 3 and {r["retrieval_method"] for r in merged} == {"hybrid_context"}
    assert rr.merge_context_results([], []) == []
    assert [r["knowledge_id"] for r in rr.merge_context_results(required, [])] == ["K_A", "K_B", "K_C"]


def test_merge_does_not_modify_inputs():
    required = required_for(THREE, {"core": {"EA": 1, "L": 2, "R": 3}})
    semantic = rr.retrieve_semantic_context(QV, THREE, VECTORS3, 2)
    r_before, s_before = deepcopy(required), deepcopy(semantic)
    merged = rr.merge_context_results(required, semantic)
    for item in merged:
        item["retrieval_method"] = "changed"
        item["similarity"] = -1
    assert required == r_before and semantic == s_before


# ---- 7. 실제 저장 벡터로 통합 검색 ----

@pytest.fixture
def no_embedding_api(monkeypatch):
    """통합 검색 중 임베딩 API(클라이언트 생성·요청)를 부르면 실패한다."""
    calls = []

    def boom(name):
        def fail(*args, **kwargs):
            calls.append(name)
            raise AssertionError(f"통합 검색 중 임베딩 API 호출: {name}")
        return fail

    for module, names in ((report_embeddings, ("embed_text", "embed_texts", "create_embedding_client",
                                               "_request_embeddings", "AsyncOpenAI")),
                          (rr, ("embed_texts", "AsyncOpenAI"))):
        for name in names:
            monkeypatch.setattr(module, name, boom(name))
    return calls


@pytest.mark.parametrize("top_k, hybrid", [(1, ["CONTROL_CONTEXT_003"]),
                                           (2, ["CONTROL_CONTEXT_001", "CONTROL_CONTEXT_003"]),
                                           (3, REAL_IDS)])
def test_integrated_control_retrieval_with_stored_vectors(no_embedding_api, top_k, hybrid):
    summary = nested_summary("0", 3)
    before = deepcopy(summary)
    results = rr.retrieve_control_context(summary, top_k=top_k)
    assert no_embedding_api == []
    assert summary == before
    # 필수 전문 지식 3개는 top_k와 상관없이 모두 남고, 의미 검색 상위 top_k개만 hybrid
    assert [r["knowledge_id"] for r in results] == REAL_IDS
    assert sorted(r["knowledge_id"] for r in results if r["retrieval_method"] == "hybrid_context") == hybrid
    for r in results:
        assert ("similarity" in r) == (r["knowledge_id"] in hybrid)
        if "similarity" in r:
            assert -1.0 <= r["similarity"] <= 1.0
        assert set(r["evidence"]) | set(r["unavailable_indicators"]) == set(r["related_paths"])
    # 유사도는 저장된 쿼리 벡터·전문 지식 벡터로 직접 계산한 값과 같다
    k = rr.load_control_context()
    vectors = rr.load_context_vectors(k, KNOWLEDGE_DIR / "control_vectors.json")
    query = rr.load_query_vector(rr.build_control_query_text(), KNOWLEDGE_DIR / "control_query_vector.json")
    expected_rank = sorted(REAL_IDS, key=lambda kid: expected_similarity(query, vectors[kid]), reverse=True)
    assert sorted(expected_rank[:top_k]) == hybrid
    for r in results:
        if "similarity" in r:
            assert r["similarity"] == pytest.approx(expected_similarity(query, vectors[r["knowledge_id"]]))


def test_integrated_retrieval_reports_missing_indicators(no_embedding_api):
    summary = nested_summary("0", 3)
    del summary["core"]["EA"]
    summary["core"]["EB"] = {"left": 0, "right": "0"}  # 0값은 누락이 아니다
    results = {r["knowledge_id"]: r for r in rr.retrieve_control_context(summary)}
    for r in results.values():
        assert "core.EA" in r["unavailable_indicators"] and "core.EA" not in r["evidence"]
    assert results["CONTROL_CONTEXT_002"]["evidence"]["core.EB.left"] == 0
    assert results["CONTROL_CONTEXT_002"]["evidence"]["core.EB.right"] == "0"


def test_real_knowledge_files_unchanged_by_this_module():
    assert real_hashes() == REAL_HASHES_AT_IMPORT
