"""보고서 RAG: 전문 지식 검색 결과를 보고서 생성에 넘기는 부분(app/report.py) 시험.

test_report_rag_rules.py(87개)는 해석 규칙(prepare_rule_results, [해석 규칙 판단 결과])만 본다.
여기서는 그 파일이 보지 않는 것만 확인한다.

1. prepare_context_results: 허용 근거 기준 필터링, 객체·배열·자료형 불일치·모호 경로 근거 제외,
   제외 지표(excluded_indicators)와 누락 지표(unavailable_indicators) 구분,
   출처·제한 사항·유사도·검토 상태 보존, 원본 불변(깊은 복사)
2. v7 보고서 생성: 규칙·검색 결과가 사용자 메시지에 그대로 들어가는지(직접 호출·HTTP)
3. v1~v6 보고서 생성: RAG 함수를 아예 부르지 않는다
4. 보고서 생성 중 임베딩 API(클라이언트 생성 포함) 미호출

요약표는 가상 값, 실제 전문 지식·벡터 파일은 읽기만 한다. 실제 API 호출 없음.
"""
import asyncio
import json
import math
from copy import deepcopy

import pytest
from fastapi.testclient import TestClient

import app.report as report
import app.report_embeddings as report_embeddings
import app.report_retriever as report_retriever
from app.interpretation_rules import evaluate_control
from app.llm import FakeClient
from app.report import (
    flatten_summary,
    generate_report_draft,
    prepare_context_results,
    prepare_rule_results,
    report_settings,
)
from app.report_main import create_app
from app.report_prompts import load_report_prompt
from app.report_retriever import retrieve_control_context
from app.report_schemas import ReportDraftRequest
from tests.test_report_rag_rules import ADJ_D, DRAFT_URL, OK_OUTPUT, nested_summary
from tests.report_prompt_pin import pin_legacy_report_defaults

CONTEXT_MARK = "[전문 지식 검색 결과]\n"
RULE_MARK = "[해석 규칙 판단 결과]\n"
KEEP_KEYS = ("knowledge_id", "step", "indicator", "related_paths", "description", "report_guidance",
             "limitations", "source", "knowledge_version", "verification_status", "clinical_review_status",
             "requires_age_for_normative_interpretation", "automatic_normative_interpretation",
             "unavailable_indicators", "retrieval_method", "similarity")


def json_after(user: str, mark: str):
    _, found, rest = user.partition(mark)
    assert found, f"사용자 메시지에 {mark!r} 없음"
    value, _ = json.JSONDecoder().raw_decode(rest.lstrip())
    return value


def as_json(value):
    return json.loads(json.dumps(value, ensure_ascii=False))


@pytest.fixture
def no_embedding_api(monkeypatch):
    """보고서 생성 중 임베딩 API를 쓰면 실패한다(클라이언트 생성·요청 모두)."""
    calls = []

    def boom(name):
        def fail(*args, **kwargs):
            calls.append(name)
            raise AssertionError(f"보고서 생성 중 임베딩 API 호출: {name}")
        return fail

    for module, names in ((report_embeddings, ("embed_text", "embed_texts", "create_embedding_client",
                                               "_request_embeddings", "AsyncOpenAI")),
                          (report_retriever, ("embed_texts", "AsyncOpenAI"))):
        for name in names:
            monkeypatch.setattr(module, name, boom(name))
    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)
    return calls


# ---- 1. prepare_context_results ----

def tricky_summary() -> dict:
    """근거 제외 사유가 골고루 생기는 가상 요약표."""
    s = nested_summary("0", 3)
    s["core"]["Adj es"] = [5, 6]       # 배열 → 제외
    del s["core"]["R"]                  # 누락 → unavailable
    s["core.EA"] = "5.5"                # 평평한 같은 경로 → flatten에서 모호 → 제외
    return s


def test_context_evidence_filtered_and_reasons_separated(no_embedding_api):
    summary = tricky_summary()
    available = flatten_summary(summary)
    assert "core.EA" not in available and "core.Adj es" not in available
    results = retrieve_control_context(summary)
    prepared = {r["knowledge_id"]: r for r in prepare_context_results(results, available)}

    first = prepared["CONTROL_CONTEXT_001"]  # EA, Adj D, Adj es, EB, L
    assert first["evidence"] == {"core.Adj D": "0", "core.L": 0.88, "core.EB.left": "3", "core.EB.right": "2.5"}
    assert first["excluded_indicators"] == ["core.EA", "core.Adj es"]  # 모호·배열
    assert first["unavailable_indicators"] == []

    lam = prepared["CONTROL_CONTEXT_003"]  # L, R, EA, EB, Adj D
    assert lam["unavailable_indicators"] == ["core.R"]          # 누락은 unavailable에만
    assert "core.R" not in lam["excluded_indicators"]
    assert lam["excluded_indicators"] == ["core.EA"]

    eb = prepared["CONTROL_CONTEXT_002"]  # EB.left, EB.right, EA, Adj D
    assert eb["evidence"] == {"core.EB.left": "3", "core.EB.right": "2.5", "core.Adj D": "0"}

    for r in prepared.values():
        assert not set(r["excluded_indicators"]) & set(r["unavailable_indicators"])
        assert all(not isinstance(v, (dict, list)) for v in r["evidence"].values())
        assert set(r["evidence"]) <= set(available)


@pytest.mark.parametrize("evidence_value, available_value, kept", [
    ({"a": 1}, 1, False),           # 객체
    ([1, 2], 1, False),             # 배열
    ([], None, False),              # 빈 배열
    ({}, None, False),              # 빈 객체
    ("0.88", 0.88, False),          # 문자열 ↔ 숫자
    (True, 1, False),               # bool ↔ 숫자
    (None, "-", False),             # null ↔ 문자열
    (math.nan, 1.0, False),         # NaN
    (15.0, 15, True),               # JSON 숫자는 정수·실수 같게 본다
    ("0", "0", True),
    (None, None, False),            # null: RAG 근거에서 제외(v7 null 정책 변경으로 True → False)
    (False, False, True),
], ids=["object", "array", "empty-array", "empty-object", "str-vs-num", "bool-vs-int", "null-vs-str",
        "nan", "float-int", "str", "null", "false"])
def test_context_evidence_value_rules(evidence_value, available_value, kept):
    item = {"knowledge_id": "K", "step": 1, "evidence": {"p": evidence_value}, "unavailable_indicators": []}
    [out] = prepare_context_results([item], {"p": available_value})
    if kept:
        assert out["evidence"] == {"p": available_value}
        assert type(out["evidence"]["p"]) is type(available_value)  # 요약표 쪽 값·자료형을 쓴다
        assert out["excluded_indicators"] == []
    else:
        # 값이 든 객체는 안의 경로(p.a)로 풀어서 본다
        excluded = ["p.a"] if evidence_value == {"a": 1} else ["p"]
        assert out["evidence"] == {} and out["excluded_indicators"] == excluded


def test_context_path_not_in_allowed_list_is_excluded():
    item = {"knowledge_id": "K", "step": 1, "evidence": {"p": 1, "q": 2}, "unavailable_indicators": ["z"]}
    [out] = prepare_context_results([item], {"p": 1})
    assert out["evidence"] == {"p": 1}
    assert out["excluded_indicators"] == ["q"] and out["unavailable_indicators"] == ["z"]


def test_semantic_only_item_without_evidence():
    item = {"knowledge_id": "K", "step": 1, "similarity": 0.42, "retrieval_method": "semantic_context"}
    [out] = prepare_context_results([item], {"p": 1})
    assert out["evidence"] == {} and out["excluded_indicators"] == []
    assert out["similarity"] == 0.42 and out["retrieval_method"] == "semantic_context"


def test_context_metadata_preserved(no_embedding_api):
    summary = nested_summary("0", 3)
    results = retrieve_control_context(summary, top_k=1)
    prepared = prepare_context_results(results, flatten_summary(summary))
    assert [p["knowledge_id"] for p in prepared] == [r["knowledge_id"] for r in results]
    for original, out in zip(results, prepared):
        for key in KEEP_KEYS:
            assert (key in out) == (key in original)
            if key in original:
                assert out[key] == original[key]
    assert any("similarity" in p for p in prepared) and any("similarity" not in p for p in prepared)
    assert all(p["clinical_review_status"] == "pending" and p["limitations"] and p["source"]["title"]
               for p in prepared)


def test_context_preparation_does_not_change_inputs(no_embedding_api):
    summary = tricky_summary()
    available = flatten_summary(summary)
    results = retrieve_control_context(summary)
    results_before, available_before, summary_before = deepcopy(results), deepcopy(available), deepcopy(summary)
    prepared = prepare_context_results(results, available)
    assert results == results_before and available == available_before
    # 결과를 고쳐도 원래 검색 결과·요약표·전문 지식 파일 내용에 번지지 않는다(깊은 복사)
    prepared[0]["source"]["title"] = "바뀜"
    prepared[0]["limitations"].append("바뀜")
    prepared[0]["related_paths"].clear()
    assert results == results_before and summary == summary_before
    fresh = retrieve_control_context(summary)
    assert fresh == results_before


# ---- 2. v7 보고서 생성: 규칙·검색 결과 전달 ----

class SystemCapturingClient(FakeClient):
    async def complete(self, system, user, schema=None, **kwargs):
        self.last_system = system
        return await super().complete(system, user, schema, **kwargs)


def v7_draft(summary, script=None):
    s = report_settings(backoff=0.0)
    fake = SystemCapturingClient(s, script=[script or OK_OUTPUT])
    draft = asyncio.run(generate_report_draft(ReportDraftRequest(examId=11, summary=summary), fake,
                                              load_report_prompt(s.prompts_dir, 7), s))
    return draft, fake


@pytest.mark.parametrize("summary_factory", [lambda: nested_summary("0", 3), tricky_summary],
                         ids=["nested", "tricky"])
def test_v7_user_message_carries_prepared_rules_and_contexts(no_embedding_api, summary_factory):
    summary = summary_factory()
    before = deepcopy(summary)
    draft, fake = v7_draft(summary)
    assert draft.promptVersion == "v7" and fake.calls == 1
    available = flatten_summary(summary)
    expected_contexts = as_json(prepare_context_results(retrieve_control_context(summary), available))
    expected_rules = as_json(prepare_rule_results(evaluate_control(summary), available))
    assert json_after(fake.last_user, CONTEXT_MARK) == expected_contexts
    assert json_after(fake.last_user, RULE_MARK) == expected_rules
    assert fake.last_system == load_report_prompt(report_settings().prompts_dir, 7).text
    assert summary == before
    assert no_embedding_api == []


def test_v7_http_contexts_reach_llm_with_similarity_and_sources(no_embedding_api, monkeypatch):
    pin_legacy_report_defaults(monkeypatch)
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=[OK_OUTPUT])
    summary = nested_summary("0", 3)
    r = TestClient(create_app(s, fake)).post(DRAFT_URL, json={"examId": 12, "summary": summary})
    assert r.status_code == 200, r.text
    assert r.json()["promptVersion"] == "v7"
    contexts = json_after(fake.last_user, CONTEXT_MARK)
    assert [c["knowledge_id"] for c in contexts] == ["CONTROL_CONTEXT_001", "CONTROL_CONTEXT_002",
                                                     "CONTROL_CONTEXT_003"]
    assert all(c["retrieval_method"] == "hybrid_context" and -1 <= c["similarity"] <= 1 for c in contexts)
    assert all(c["source"]["title"] and c["limitations"] for c in contexts)
    assert {"core.EB.left", "core.EB.right"} <= set(contexts[0]["evidence"])  # 묶인 값은 풀어서 간다
    assert no_embedding_api == []


# ---- 3. v1~v6: RAG 미사용 ----

@pytest.mark.parametrize("version", [1, 2, 3, 4, 5, 6])
def test_old_versions_do_not_touch_rag(monkeypatch, no_embedding_api, version):
    used = []

    def forbid(name):
        def fail(*args, **kwargs):
            used.append(name)
            raise AssertionError(f"v{version}에서 RAG 함수 호출: {name}")
        return fail

    for name in ("evaluate_control", "retrieve_control_context", "prepare_rule_results", "prepare_context_results"):
        monkeypatch.setattr(report, name, forbid(name))
    s = report_settings(backoff=0.0)
    fake = FakeClient(s, script=[OK_OUTPUT])
    draft = asyncio.run(generate_report_draft(ReportDraftRequest(examId=13, summary=nested_summary("0", 3)), fake,
                                              load_report_prompt(s.prompts_dir, version), s))
    assert draft.promptVersion == f"v{version}" and fake.calls == 1
    assert used == [] and no_embedding_api == []
    assert RULE_MARK.strip() not in fake.last_user and CONTEXT_MARK.strip() not in fake.last_user
    assert "[전문 지식 활용 지침]" not in fake.last_user


# ---- 4. 보고서 생성 중 임베딩 API 미호출(키가 있어도) ----

def test_v7_generation_never_creates_embedding_client_even_with_key(monkeypatch, no_embedding_api):
    monkeypatch.setenv("AI_API_KEY_OPENAI", "sk-test-not-used")
    draft, fake = v7_draft(nested_summary("-1", 2), OK_OUTPUT.replace('"0"', '"-1"'))
    assert draft.promptVersion == "v7" and fake.calls == 1
    assert no_embedding_api == []
    assert draft.evidenceScores[0].scores[0].name == ADJ_D
