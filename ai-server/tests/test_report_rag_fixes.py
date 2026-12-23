"""보고서 RAG 운영 코드 개선 4건의 회귀 방지 시험.

1. report_prompts.build_user_prompt: 지원하지 않는 버전(0·음수·실수·문자열·bool) 거부, v1~v7 유지
2. report_retriever.save_context_vectors: 저장 전 검사(ID·차원·자료형·유한성·0벡터),
   잘못된 입력이면 기존 파일 보존, 저장과 로딩이 같은 검사(같은 오류 문구)를 쓴다
3. report.py null 정책: v1~v6은 null 근거 허용 그대로, v7은 허용 목록·RAG 근거·최종 검사에서 null 제외
   (0·0.0·False는 유지, 경로 충돌 검사 뒤 제외, 요약표 원문 null 유지, 전부 null이면 LLM 호출 전 실패,
   FakeReportClient는 v6~v7에서 허용 목록 사용)
4. report_retriever.merge_context_results: 두 검색에 모두 있을 때만 hybrid, 의미 검색 중복은 첫 결과 유지

기존 시험과 겹치는 것은 넣지 않았다.
- 버전 8·99 거부: test_report_v6_fix.py::test_unsupported_version_rejected
- 로딩 쪽 벡터 불일치·잘못된 원소: test_report_retriever.py(VECTOR_CASES·BAD_ELEMENTS)
- 쿼리 벡터 저장 검사: test_report_retriever.py::test_save_query_vector_rejects_without_writing
- 겹침 없는 기본 병합·입력 불변: test_report_retriever.py merge 시험 4개
- 버전 공통 null 자료형 HTTP 시험: test_report_prompt_v6.py 4절(이번에 v7 기대값만 정책에 맞춤)

요약표는 모두 가상의 값이다. 전문 지식·벡터 파일은 읽기만 하고, 쓰는 시험은 tmp_path만 쓴다.
실제 LLM·임베딩 API는 부르지 않는다.
"""
import asyncio
import json
import math
import re
from copy import deepcopy

import pytest
from fastapi.testclient import TestClient

import app.report as report
import app.report_retriever as rr
from app.config import ROOT
from app.llm import FakeClient
from app.report import (
    FakeReportClient,
    ReportError,
    flatten_summary,
    generate_report_draft,
    report_settings,
)
from app.report_main import create_app
from app.report_prompts import REPORT_PROMPT_VERSION, build_user_prompt, load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.report_prompt_pin import pin_app_report_prompt
from tests.test_report import BACKEND_SUMMARY, DRAFT_URL, EXISTS
from tests.test_report_rag_context import CONTEXT_MARK, RULE_MARK, json_after, no_embedding_api  # noqa: F401
from tests.test_report_rag_rules import nested_summary
from tests.test_report_retriever import DIM, knowledge, unit, write_json

PROMPTS = ROOT / "prompts"
NO_EVIDENCE = "요약표에 사용할 수 있는 근거 지표가 없습니다."
ALLOWED_MARK = "[사용 가능한 근거 지표]\n"
SUMMARY_MARK = "[구조적 요약표]\n"


def output_with(name, value) -> str:
    return json.dumps({"content": "초안. 임상심리사의 추가 검토가 필요합니다.",
                       "evidenceScores": [{"section": "영역", "scores": [{"name": name, "value": value}]}]},
                      ensure_ascii=False)


def app_for(monkeypatch, version, llm=None, provider=None):
    """프롬프트 버전을 고정한 보고서 앱. llm이 없으면 FakeReportClient를 쓴다."""
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    pin_app_report_prompt(monkeypatch, version)
    if llm is None:
        s = report_settings(provider="fake", backoff=0.0)
        llm = FakeReportClient(s)
        return llm, TestClient(create_app(s, llm))
    return llm, TestClient(create_app(report_settings(backoff=0.0), llm))


def scripted(*outputs) -> FakeClient:
    return FakeClient(report_settings(backoff=0.0), script=list(outputs))


def generate(version, summary, llm):
    return asyncio.run(generate_report_draft(ReportDraftRequest(examId=5, summary=summary), llm,
                                             load_report_prompt(PROMPTS, version), report_settings(backoff=0.0)))


# =====================================================================
# 1. 프롬프트 버전 검사
# =====================================================================

INVALID_VERSIONS = [0, -1, -7, 1.0, 6.0, 7.0, "6", "7", "v7", True, False]
ARG_SETS = {
    "no-extra": {},
    "rag-args": {"rule_results": "[]", "context_results": "[]"},
}


@pytest.mark.parametrize("args", list(ARG_SETS))
@pytest.mark.parametrize("version", INVALID_VERSIONS, ids=repr)
def test_invalid_prompt_version_rejected(version, args):
    # RAG 인자가 있어도(=v7 필수 인자 검사보다 먼저) 버전 자체로 거부한다
    with pytest.raises(ValueError, match="^" + re.escape(f"지원하지 않는 보고서 프롬프트 버전입니다: {version}") + "$"):
        build_user_prompt("{}", "{}", version=version, **ARG_SETS[args])


def test_bool_version_is_not_treated_as_v1():
    # True == 1 이지만 v1 메시지를 돌려주면 안 된다(isinstance(True, int)가 참이라 따로 확인)
    v1 = build_user_prompt("{\"R\": 1}", version=1)
    assert "[구조적 요약표]" in v1
    for flag in (True, False):
        with pytest.raises(ValueError, match="지원하지 않는"):
            build_user_prompt("{\"R\": 1}", version=flag)


def test_supported_versions_one_to_seven_still_build():
    sj, aj = '{"R": 18}', '{"R": 18}'
    rag = {"rule_results": "[]", "context_results": "[]"}
    built = {v: build_user_prompt(sj, aj, version=v, **(rag if v == 7 else {})) for v in range(1, 8)}
    assert REPORT_PROMPT_VERSION == 12
    # v1~v4는 같은 기존 메시지
    assert built[1] == built[2] == built[3] == built[4]
    assert "[해석 기준 제공 상태]" not in built[4] and ALLOWED_MARK not in built[4]
    # v5: 해석 기준 상태는 있고 허용 목록은 없다
    assert "[해석 기준 제공 상태]" in built[5] and ALLOWED_MARK not in built[5]
    # v6: 허용 목록 + 해석 기준 상태, RAG 없음
    assert ALLOWED_MARK in built[6] and "[해석 기준 제공 상태]" in built[6]
    assert RULE_MARK not in built[6]
    # v7: 허용 목록 + 규칙 + 검색 결과
    assert ALLOWED_MARK in built[7] and RULE_MARK in built[7] and CONTEXT_MARK in built[7]
    assert len(set(built[v] for v in (4, 5, 6, 7))) == 4


# =====================================================================
# 2. 전문 지식 벡터 저장 전 검사
# =====================================================================

def good_vectors() -> dict:
    return {"K_A": unit(0), "K_B": unit(1)}


def with_element(value, position=5) -> list:
    v = unit(0)
    v[position] = value
    return v


# (벡터 사전 → 기대 오류 문구 일부). json_same=True면 JSON으로 그대로 옮겨져 로딩 쪽도 같은 입력이 된다.
SAVE_CASES = {
    "not-dict": (lambda: [unit(0), unit(1)], "유효하지 않은 벡터 데이터", True),
    "id-missing": (lambda: {"K_A": unit(0)}, "벡터 ID가 일치하지", True),
    "id-extra": (lambda: {**good_vectors(), "K_C": unit(2)}, "벡터 ID가 일치하지", True),
    "id-renamed": (lambda: {"K_A": unit(0), "K_X": unit(1)}, "벡터 ID가 일치하지", True),
    "short": (lambda: {"K_A": unit(0, DIM - 1), "K_B": unit(1)}, "유효하지 않은 벡터 차원", True),
    "long": (lambda: {"K_A": unit(0, DIM + 1), "K_B": unit(1)}, "유효하지 않은 벡터 차원", True),
    "empty": (lambda: {"K_A": [], "K_B": unit(1)}, "유효하지 않은 벡터 차원", True),
    "not-list": (lambda: {"K_A": "1,0", "K_B": unit(1)}, "유효하지 않은 벡터 차원", True),
    "tuple": (lambda: {"K_A": tuple(unit(0)), "K_B": unit(1)}, "유효하지 않은 벡터 차원", False),
    "bool-true": (lambda: {"K_A": with_element(True), "K_B": unit(1)}, "숫자여야", True),
    "bool-false": (lambda: {"K_A": with_element(False), "K_B": unit(1)}, "숫자여야", True),
    "str": (lambda: {"K_A": with_element("0.1"), "K_B": unit(1)}, "숫자여야", True),
    "none": (lambda: {"K_A": with_element(None), "K_B": unit(1)}, "숫자여야", True),
    "nested": (lambda: {"K_A": with_element([0.1]), "K_B": unit(1)}, "숫자여야", True),
    "nan": (lambda: {"K_A": with_element(math.nan), "K_B": unit(1)}, "유한한 숫자", True),
    "inf": (lambda: {"K_A": with_element(math.inf), "K_B": unit(1)}, "유한한 숫자", True),
    "-inf": (lambda: {"K_A": with_element(-math.inf), "K_B": unit(1)}, "유한한 숫자", True),
    "huge-int": (lambda: {"K_A": with_element(10 ** 400), "K_B": unit(1)}, "유한한 숫자", True),
    "zero-float": (lambda: {"K_A": unit(0), "K_B": [0.0] * DIM}, "크기가 0", True),
    "zero-int": (lambda: {"K_A": unit(0), "K_B": [0] * DIM}, "크기가 0", True),
    "neg-zero": (lambda: {"K_A": unit(0), "K_B": [-0.0] * DIM}, "크기가 0", True),
}


@pytest.mark.parametrize("name", list(SAVE_CASES))
def test_save_rejects_invalid_vectors_and_keeps_files(tmp_path, name):
    k = knowledge()
    make, message, _ = SAVE_CASES[name]
    # 파일이 없을 때: 만들지 않는다
    missing = tmp_path / "new.json"
    with pytest.raises(ValueError, match=message):
        rr.save_context_vectors(k, make(), missing)
    assert not missing.exists()
    # 기존 파일이 있을 때: 잘리거나 덮어써지지 않고 여전히 쓸 수 있다
    path = tmp_path / "vectors.json"
    rr.save_context_vectors(k, good_vectors(), path)
    before = path.read_bytes()
    with pytest.raises(ValueError, match=message):
        rr.save_context_vectors(k, make(), path)
    assert path.read_bytes() == before
    assert rr.load_context_vectors(k, path) == good_vectors()


@pytest.mark.parametrize("name", [n for n, c in SAVE_CASES.items() if c[2]])
def test_save_and_load_share_the_same_vector_checks(tmp_path, name):
    """같은 잘못된 벡터를 저장 함수 없이 파일에 직접 써도 로딩이 같은 문구로 거부한다."""
    k = knowledge()
    make, message, _ = SAVE_CASES[name]
    vectors = make()
    with pytest.raises(ValueError) as saved:
        rr.save_context_vectors(k, vectors, tmp_path / "s.json")
    path = write_json(tmp_path / "l.json", {"schema_version": "1.0", "embedding_model": rr.EMBEDDING_MODEL,
                                            "dimension": DIM, "source_hash": rr.calculate_source_hash(k),
                                            "vectors": vectors})  # NaN·Infinity·큰 정수 원문 그대로
    with pytest.raises(ValueError) as loaded:
        rr.load_context_vectors(k, path)
    assert str(saved.value) == str(loaded.value)
    assert message in str(saved.value)


def test_saved_file_is_strict_json_and_input_untouched(tmp_path):
    k, vectors = knowledge(), {"K_A": [0.5] * DIM, "K_B": unit(1)}
    before = deepcopy(vectors)
    path = tmp_path / "vectors.json"
    rr.save_context_vectors(k, vectors, path)
    assert vectors == before
    text = path.read_text(encoding="utf-8")
    assert "NaN" not in text and "Infinity" not in text
    json.loads(text, parse_constant=lambda c: pytest.fail(f"비표준 JSON 상수 {c}"))


# =====================================================================
# 3. null 근거 정책(v1~v6 허용 유지, v7 제외)
# =====================================================================

TYPED = {"none": None, "zero": 0, "zero_float": 0.0, "f": False, "empty": "", "zero_str": "0",
         "null_str": "null", "nested": {"none": None, "zero": 0}, "R": 18}


def test_flatten_include_null_false_drops_only_null():
    flat = flatten_summary(TYPED, include_null=False)
    assert list(flat) == ["zero", "zero_float", "f", "empty", "zero_str", "null_str", "nested.zero", "R"]
    assert type(flat["zero"]) is int and type(flat["zero_float"]) is float and flat["f"] is False
    # 기본값(v1~v6)은 null을 그대로 둔다
    full = flatten_summary(TYPED)
    assert full["none"] is None and full["nested.none"] is None and len(full) == len(flat) + 2


@pytest.mark.parametrize("summary", [
    {"a.b": None, "a": {"b": 1}, "R": 1},
    {"a.b": 1, "a": {"b": None}, "R": 1},
    {"a.b": None, "a": {"b": None}, "R": 1},
], ids=["flat-null", "nested-null", "both-null"])
def test_null_excluded_only_after_collision_check(summary):
    # null을 먼저 빼면 충돌하던 경로가 살아나 "a.b": 1이 근거가 된다 → 두 정책 모두 a.b는 모호로 제외
    assert flatten_summary(summary, include_null=False) == {"R": 1}
    assert flatten_summary(summary) == {"R": 1}


@pytest.mark.parametrize("version", range(1, 8), ids=lambda v: f"v{v}")
def test_null_evidence_from_llm_by_version_direct(version, no_embedding_api):
    """실제 생성 함수에서 가짜 LLM이 null 근거를 돌려줄 때: v1~v6 통과, v7 502(재요청 없음)."""
    llm = scripted(output_with("비고 점수", None), output_with("R", 18))
    if version < 7:
        result = generate(version, BACKEND_SUMMARY, llm)
        assert result.evidenceScores[0].scores[0].value is None
        assert result.promptVersion == f"v{version}"
    else:
        with pytest.raises(ReportError) as e:
            generate(version, BACKEND_SUMMARY, llm)
        assert (e.value.status_code, e.value.code, e.value.message) == (502, "OUTPUT_CHECK_FAILED", EXISTS)
    assert llm.calls == 1 and len(llm.script) == 1
    assert no_embedding_api == []


def null_rag_summary() -> dict:
    """RAG 규칙·검색이 실제로 도는 14개 영역 구조에 null·0·0.0·False를 섞은 가상 요약표."""
    s = nested_summary("0", 3)
    s["core"]["L"] = None            # 필수 전문 지식(CONTROL_CONTEXT_001·003)이 쓰는 지표
    s["core"]["SumT"] = 0
    s["core"]["FM"] = 0.0
    s["specialIndices"]["HVI"]["positive"] = False
    s["memo"] = None
    return s


@pytest.mark.parametrize("version, status", [(6, 200), (7, 502)], ids=["v6", "v7"])
def test_null_evidence_over_http_v6_accepts_v7_rejects(monkeypatch, no_embedding_api, version, status):
    llm, http = app_for(monkeypatch, version, scripted(output_with("core.L", None)))
    r = http.post(DRAFT_URL, json={"examId": 9, "summary": null_rag_summary()})
    assert r.status_code == status, r.text
    if version == 6:
        assert r.json()["promptVersion"] == "v6"
        assert r.json()["evidenceScores"][0]["scores"] == [{"name": "core.L", "value": None}]
    else:
        assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": EXISTS}}
    assert llm.calls == 1 and llm.script == []
    assert no_embedding_api == []


def test_v7_user_message_keeps_summary_null_but_drops_null_evidence(monkeypatch, no_embedding_api):
    llm, http = app_for(monkeypatch, 7, scripted(output_with("core.SumT", 0)))
    r = http.post(DRAFT_URL, json={"examId": 9, "summary": null_rag_summary()})
    assert r.status_code == 200, r.text
    user = llm.last_user

    # 요약표 원문은 null을 그대로 보여 준다
    shown = json_after(user, SUMMARY_MARK)
    assert shown == null_rag_summary()
    assert shown["core"]["L"] is None and shown["memo"] is None

    # 허용 목록: null 경로만 빠지고 0·0.0·False는 자료형 그대로 남는다
    allowed = json_after(user, ALLOWED_MARK)
    assert allowed == flatten_summary(null_rag_summary(), include_null=False)
    assert "core.L" not in allowed and "memo" not in allowed
    assert type(allowed["core.SumT"]) is int and allowed["core.SumT"] == 0
    assert type(allowed["core.FM"]) is float and allowed["core.FM"] == 0.0
    assert allowed["specialIndices.HVI.positive"] is False

    # 규칙·검색 결과 근거에도 null이 없다. core.L은 근거가 아니라 누락 지표로만 나온다
    rules, contexts = json_after(user, RULE_MARK), json_after(user, CONTEXT_MARK)
    for item in rules + contexts:
        assert None not in item.get("evidence", {}).values()
        assert "core.L" not in item.get("evidence", {})
    with_l = [c for c in contexts if "core.L" in c.get("related_paths", [])]
    assert with_l, "core.L을 쓰는 전문 지식이 검색 결과에 있어야 함"
    for c in with_l:
        assert "core.L" in c["unavailable_indicators"] and "core.L" not in c["excluded_indicators"]


@pytest.mark.parametrize("name, value", [("core.SumT", 0), ("core.FM", 0.0), ("core.FM", 0),
                                         ("specialIndices.HVI.positive", False)])
def test_v7_keeps_zero_and_false_evidence(monkeypatch, no_embedding_api, name, value):
    llm, http = app_for(monkeypatch, 7, scripted(output_with(name, value)))
    r = http.post(DRAFT_URL, json={"examId": 9, "summary": null_rag_summary()})
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"] == [{"name": name, "value": value}]


def test_v7_null_lookalikes_are_not_null(monkeypatch, no_embedding_api):
    # null 대신 0·False·"null"을 돌려주면 자료형 불일치로 거부(null 경로는 허용 목록에 없음 → EXISTS)
    for wrong in (0, False, "null", ""):
        llm, http = app_for(monkeypatch, 7, scripted(output_with("core.L", wrong)))
        r = http.post(DRAFT_URL, json={"examId": 9, "summary": null_rag_summary()})
        assert r.status_code == 502 and r.json()["error"]["message"] == EXISTS, wrong


FIRST_NULL = {"examId": 3, "summary": {"비고": None, "R": 18, "zero": 0}}


@pytest.mark.parametrize("version, expected", [
    (5, {"name": "비고", "value": None}),   # v1~v5: 요약표에서 직접 뽑는 기존 방식(null 포함)
    (6, {"name": "비고", "value": None}),   # v6: 허용 목록(null 포함)
    (7, {"name": "R", "value": 18}),        # v7: 허용 목록(null 제외)
], ids=["v5", "v6", "v7"])
def test_fake_report_client_follows_allowed_list(monkeypatch, no_embedding_api, version, expected):
    """FakeReportClient 끝까지(HTTP): v7에서 요약표를 직접 읽으면 null 근거를 내서 502가 된다."""
    f, http = app_for(monkeypatch, version)
    r = http.post(DRAFT_URL, json=FIRST_NULL)
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"] == [expected]
    assert r.json()["promptVersion"] == f"v{version}"
    assert f.calls == 1


ALL_NULL = [
    {"a": None},
    {"a": None, "b": {"c": None}},
    {"a": None, "arr": [1, 2], "obj": {}},
    {"a.b": 1, "a": {"b": 2}, "n": None},  # 모호 경로 + null
]


@pytest.mark.parametrize("summary", ALL_NULL, ids=["one", "nested", "with-array", "with-ambiguous"])
def test_v7_all_null_fails_before_llm_and_rag(monkeypatch, summary):
    rag_calls = []
    for name in ("evaluate_control", "retrieve_control_context"):
        monkeypatch.setattr(report, name, lambda *a, _n=name, **k: rag_calls.append(_n) or [])
    for llm in (scripted(output_with("a", None)), None):
        f, http = app_for(monkeypatch, 7, llm)
        r = http.post(DRAFT_URL, json={"examId": 4, "summary": summary})
        assert r.status_code == 502
        assert r.json() == {"error": {"code": "OUTPUT_CHECK_FAILED", "message": NO_EVIDENCE}}
        assert f.calls == 0
    assert rag_calls == []


@pytest.mark.parametrize("summary", ALL_NULL[:3], ids=["one", "nested", "with-array"])
def test_v6_all_null_still_calls_llm(monkeypatch, summary):
    f, http = app_for(monkeypatch, 6)
    r = http.post(DRAFT_URL, json={"examId": 4, "summary": summary})
    assert r.status_code == 200, r.text
    assert r.json()["evidenceScores"][0]["scores"][0]["value"] is None
    assert f.calls == 1


# =====================================================================
# 4. 필수 검색 + 의미 검색 병합의 중복 ID
# =====================================================================

def required_item(kid, step, evidence, unavailable):
    return {"knowledge_id": kid, "step": step, "evidence": evidence,
            "unavailable_indicators": unavailable, "retrieval_method": "required_context"}


def semantic_item(kid, step, similarity):
    return {"knowledge_id": kid, "step": step, "similarity": similarity, "retrieval_method": "semantic_context"}


REQUIRED = [required_item("K_A", 1, {"core.EA": "5.5"}, []),
            required_item("K_B", 2, {"core.L": 0.88}, ["core.R"]),
            required_item("K_C", 3, {}, ["core.EB"])]


def test_semantic_only_duplicate_stays_semantic_and_keeps_first():
    semantic = [semantic_item("K_Z", 2, 0.40), semantic_item("K_Z", 2, 0.95)]
    merged = rr.merge_context_results(deepcopy(REQUIRED), semantic)
    z = [m for m in merged if m["knowledge_id"] == "K_Z"]
    assert len(z) == 1
    assert z[0]["retrieval_method"] == "semantic_context"  # 필수 검색에 없으면 hybrid가 아니다
    assert z[0]["similarity"] == 0.40                       # 첫 번째 결과 유지
    assert "evidence" not in z[0] and "unavailable_indicators" not in z[0]


def test_required_overlap_duplicate_is_hybrid_with_first_similarity():
    semantic = [semantic_item("K_B", 2, 0.30), semantic_item("K_B", 2, 0.99)]
    merged = rr.merge_context_results(deepcopy(REQUIRED), semantic)
    b = [m for m in merged if m["knowledge_id"] == "K_B"]
    assert len(b) == 1
    assert b[0]["retrieval_method"] == "hybrid_context" and b[0]["similarity"] == 0.30
    # 필수 검색의 근거·누락 지표를 잃지 않는다
    assert b[0]["evidence"] == {"core.L": 0.88} and b[0]["unavailable_indicators"] == ["core.R"]


def test_mixed_duplicates_order_and_methods():
    semantic = [semantic_item("K_C", 3, 0.7), semantic_item("K_Z", 2, 0.6), semantic_item("K_C", 3, 0.1),
                semantic_item("K_Z", 2, 0.9), semantic_item("K_Y", 0, 0.5)]
    required, before = deepcopy(REQUIRED), deepcopy(semantic)
    merged = rr.merge_context_results(required, semantic)
    # 해석 단계 순서, 같은 단계는 필수 검색 항목이 먼저(정렬 안정성)
    assert [m["knowledge_id"] for m in merged] == ["K_Y", "K_A", "K_B", "K_Z", "K_C"]
    by = {m["knowledge_id"]: m for m in merged}
    assert {k: by[k]["retrieval_method"] for k in by} == {
        "K_Y": "semantic_context", "K_A": "required_context", "K_B": "required_context",
        "K_Z": "semantic_context", "K_C": "hybrid_context"}
    assert (by["K_C"]["similarity"], by["K_Z"]["similarity"]) == (0.7, 0.6)
    assert by["K_C"]["unavailable_indicators"] == ["core.EB"] and by["K_C"]["evidence"] == {}
    assert "similarity" not in by["K_A"] and "similarity" not in by["K_B"]
    assert required == REQUIRED and semantic == before  # 입력 불변
