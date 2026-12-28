"""v11 보고서 생성(서버 검증 해석 계획) 통합 및 회귀 테스트.

- 운영 코드(app/), 프롬프트(prompts/), 전문 지식(report_knowledge/)은 읽기 전용으로만 사용한다.
- LLM은 app.llm.FakeClient의 script로 대체한다. 실제 OpenAI·Anthropic·임베딩 API를 호출하지 않는다.
- 루프백 이외의 소켓 접속과 임베딩 함수 호출을 차단한다.
- 합성 요약표 tests/data/synthetic_structural_summary_sections.json만 사용한다(Desktop 외부 데이터 없음).
- 기존 테스트(test_report_interpretation.py 등)가 단위 수준에서 확인한 정책·계획 생성 로직은
  다시 확인하지 않고, generate_report_draft·build_user_prompt·validate_v11_report_output·HTTP 경로에서
  실제로 연결되어 동작하는지를 확인한다.
- 테스트 이름 접두사(test_A_ ~ test_F_)는 작업 지시서 5절의 영역을 나타낸다.
"""

from __future__ import annotations

import asyncio
import json
import socket
from copy import deepcopy
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient

import app.report as report
import app.report_evidence as report_evidence
import app.report_interpretation as report_interpretation
import app.report_retriever as report_retriever
from app.config import ROOT
from app.interpretation_rules import KNOWLEDGE_DIR
from app.llm import FakeClient, QuotaExceededError, RetryableLLMError
from app.report import ReportError, generate_report_draft, report_settings, validate_v11_report_output
from app.report_main import create_app
from app.report_prompts import (
    MAX_REPORT_PROMPT_VERSION,
    PROMPT_VERSION,
    REPORT_PROMPT_VERSION,
    build_user_prompt,
    load_report_prompt,
)
from app.report_schemas import LLMReportOutput, ReportDraftRequest
from tests.report_prompt_pin import pin_app_report_prompt

PROMPTS = ROOT / "prompts"
DRAFT_URL = "/internal/reports/draft"
SYNTHETIC = Path(__file__).resolve().parent / "data" / "synthetic_structural_summary_sections.json"

# 작업 시점의 프롬프트 fingerprint(sha256 앞 12자리). 프롬프트 파일이 바뀌면 실패해야 한다.
PROMPT_FINGERPRINTS = {
    1: "219b7afc451f",
    2: "2d14e8800af7",
    3: "48659303843e",
    4: "4d98f9c908b7",
    5: "7477b93c0e48",
    6: "4d6565816faa",
    7: "304defc195d5",
    8: "018070f8a075",
    9: "1171a3effddc",
    10: "7e130741fa6c",
    11: "42bb8bd62da7",
    12: "fbdc9a8bfd68",
    13: "8019a4156aff",
    14: "6ce5ccfefa51",
    15: "c2d1a785209f",
    16: "18e89d85fd94",
}

CONTROL_PATHS = ["core.EA", "core.Adj D", "core.EB.left", "core.EB.right", "core.L", "core.R"]

REQUIRED = {
    "core.EA": "3.5",
    "core.Adj D": "-3",
    "core.EB.left": "2",
    "core.EB.right": "1.5",
    "core.L": 0.57,
    "core.R": 22,
}

# core 아래 키(요약표 원본의 키 이름)
CORE_KEY = {
    "core.EA": ("EA",),
    "core.Adj D": ("Adj D",),
    "core.EB.left": ("EB", "left"),
    "core.EB.right": ("EB", "right"),
    "core.L": ("L",),
    "core.R": ("R",),
}

V11_HEADINGS = [
    "[구조적 요약표]",
    "[사용 가능한 근거 지표]",
    "[해석 규칙 판단 결과]",
    "[전문 지식 검색 결과]",
    "[필수 근거 추출 결과]",
    "[서버 검증 해석 계획]",
]

NORMAL_CONTENT = (
    "## 통제와 스트레스 내성\n"
    "EA는 3.5, Adj D는 -3으로 확인됩니다. EB는 좌측 2, 우측 1.5이며 "
    "Lambda(L)는 0.57, R은 22입니다. 두 지표의 관계는 서버가 제공한 범위 안에서만 검토합니다.\n"
    "근거 없는 규준 판단은 하지 않았으며 임상심리사의 추가 검토가 필요합니다."
)


# ---------------------------------------------------------------------------
# 공통 안전장치
# ---------------------------------------------------------------------------

NETWORK_ATTEMPTS: list[str] = []


@pytest.fixture(autouse=True)
def _offline(monkeypatch):
    """루프백 이외 소켓 접속, 임베딩 API, 보고서 환경변수 전환을 막는다."""

    original_connect = socket.socket.connect

    def guarded_connect(self, address, *args, **kwargs):
        host = address[0] if isinstance(address, tuple) else address
        if host not in ("127.0.0.1", "::1", "localhost"):
            NETWORK_ATTEMPTS.append(str(host))
            raise RuntimeError(f"외부 네트워크 접속 차단: {host}")
        return original_connect(self, address, *args, **kwargs)

    monkeypatch.setattr(socket.socket, "connect", guarded_connect)

    async def no_embedding(*args, **kwargs):
        raise AssertionError("보고서 생성 중 임베딩 API 호출")

    monkeypatch.setattr(report_retriever, "embed_texts", no_embedding)

    for name in ("AI_REPORT_PROVIDER", "AI_REPORT_MODEL"):
        monkeypatch.delenv(name, raising=False)


# ---------------------------------------------------------------------------
# 도우미
# ---------------------------------------------------------------------------

def load_summary() -> dict[str, Any]:
    return json.loads(SYNTHETIC.read_text(encoding="utf-8"))


def set_core(summary: dict, path: str, value: Any, *, delete: bool = False) -> dict:
    keys = CORE_KEY[path]
    node = summary["core"]
    for key in keys[:-1]:
        node = node[key]
    if delete:
        node.pop(keys[-1], None)
    else:
        node[keys[-1]] = value
    return summary


def output(
    scores: dict[str, Any] | None = None,
    *,
    content: str = NORMAL_CONTENT,
    sections: list[dict] | None = None,
) -> str:
    if sections is None:
        scores = REQUIRED if scores is None else scores
        sections = [{
            "section": "통제와 스트레스 내성",
            "scores": [{"name": k, "value": v} for k, v in scores.items()],
        }]
    return json.dumps({"content": content, "evidenceScores": sections}, ensure_ascii=False)


def settings():
    return report_settings(backoff=0.0)


def run(
    summary: dict,
    script: list,
    version: int = 11,
) -> tuple[Any, FakeClient]:
    s = settings()
    fake = FakeClient(s, script=list(script))
    prompt = load_report_prompt(PROMPTS, version)
    request = ReportDraftRequest(examId=7, summary=summary)
    result = asyncio.run(generate_report_draft(request, fake, prompt, s))
    return result, fake


def run_error(summary: dict, script: list, version: int = 11) -> tuple[ReportError, FakeClient]:
    s = settings()
    fake = FakeClient(s, script=list(script))
    prompt = load_report_prompt(PROMPTS, version)
    request = ReportDraftRequest(examId=7, summary=summary)
    with pytest.raises(ReportError) as info:
        asyncio.run(generate_report_draft(request, fake, prompt, s))
    return info.value, fake


def section_json(user: str, heading: str) -> Any:
    """사용자 프롬프트의 [heading] 바로 뒤 JSON 값을 읽는다."""
    marker = heading + "\n"
    index = user.index(marker) + len(marker)
    value, _ = json.JSONDecoder().raw_decode(user[index:].lstrip())
    return value


def v11_inputs(summary: dict) -> dict[str, Any]:
    """정상 응답으로 v11을 실행하고 사용자 프롬프트에 실제로 전달된 자료를 돌려준다."""
    result, fake = run(summary, [output(_required_for(summary))])
    user = fake.last_user
    return {
        "user": user,
        "result": result,
        "allowed": section_json(user, "[사용 가능한 근거 지표]"),
        "rules": section_json(user, "[해석 규칙 판단 결과]"),
        "contexts": section_json(user, "[전문 지식 검색 결과]"),
        "required": section_json(user, "[필수 근거 추출 결과]"),
        "plan": section_json(user, "[서버 검증 해석 계획]"),
    }


def _required_for(summary: dict) -> dict[str, Any]:
    """요약표에서 사용 가능한 필수 근거만 골라 정상 LLM 응답 근거로 쓴다(서버 계산 재현)."""
    flat = report.flatten_summary(summary, include_null=False)
    allowed = report_interpretation.filter_control_plan_evidence(flat)
    rules = report.prepare_v11_rule_results(report.evaluate_control(summary), allowed)
    contexts = report.prepare_v11_context_results(report.retrieve_control_context(summary), allowed)
    required = report_evidence.collect_required_evidence(
        policy=report_evidence.load_control_evidence_policy(),
        rule_results=rules,
        context_ids=[c["knowledge_id"] for c in contexts],
        allowed_evidence=allowed,
    )
    scores = dict(required["required_evidence"])
    if not scores:
        # 필수 근거가 모두 결측이면 사용 가능한 다른 근거 하나를 쓴다.
        name = next(p for p in allowed if not p.startswith("core."))
        scores = {name: allowed[name]}
    return scores


def reference_plan(allowed: dict) -> dict:
    policy = report_interpretation.load_control_interpretation_policy()
    knowledge = report_retriever.load_context_knowledge(KNOWLEDGE_DIR / "control_context.json")
    return report_interpretation.build_control_interpretation_plan(
        policy=policy, context_knowledge=knowledge, allowed_evidence=allowed,
    )


def raw_policy() -> dict:
    return json.loads((KNOWLEDGE_DIR / "control_interpretation_policy.json").read_text(encoding="utf-8"))


def eb_condition_policy() -> dict:
    entry = next(e for e in raw_policy()["entries"] if e["knowledge_id"] == "CONTROL_CONTEXT_002")
    return entry["conditions"][0]


# ===========================================================================
# A. 프롬프트 관리
# ===========================================================================

@pytest.mark.parametrize("version", range(1, MAX_REPORT_PROMPT_VERSION + 1))
def test_A_prompt_loads_with_pinned_fingerprint(version):
    prompt = load_report_prompt(PROMPTS, version)
    assert prompt.version == version
    assert prompt.label == f"v{version}"
    assert prompt.text and prompt.text == prompt.text.strip()
    assert prompt.fingerprint == PROMPT_FINGERPRINTS[version]


def test_A_v11_fingerprint_matches_instruction():
    assert load_report_prompt(PROMPTS, 11).fingerprint == "42bb8bd62da7"
    assert MAX_REPORT_PROMPT_VERSION == 16
    assert set(PROMPT_FINGERPRINTS) == set(range(1, MAX_REPORT_PROMPT_VERSION + 1))


def test_A_default_version_is_v16():
    assert REPORT_PROMPT_VERSION == 16
    assert PROMPT_VERSION == "v16"
    assert load_report_prompt(PROMPTS).version == 16
    assert load_report_prompt(PROMPTS).fingerprint == PROMPT_FINGERPRINTS[16]


def test_A_auto_version_policy_unchanged():
    v5 = build_user_prompt("{}")
    v6 = build_user_prompt("{}", "{}")
    v7 = build_user_prompt("{}", "{}", rule_results="[]", context_results="[]")
    assert v5 == build_user_prompt("{}", version=5)
    assert v6 == build_user_prompt("{}", "{}", version=6)
    assert v7 == build_user_prompt("{}", "{}", version=7, rule_results="[]", context_results="[]")


def test_A_auto_version_never_selects_v11():
    # 해석 계획을 넘겨도 버전 미지정 시 기존 규칙대로 v7을 고른다(v11 자동 전환 없음).
    text = build_user_prompt(
        "{}", "{}", rule_results="[]", context_results="[]",
        required_result="{}", interpretation_plan='{"x": 1}',
    )
    assert text == build_user_prompt("{}", "{}", version=7, rule_results="[]", context_results="[]")
    assert "[서버 검증 해석 계획]" not in text
    assert "[필수 근거 추출 결과]" not in text


V11_ARGS = {
    "summary": '{"core": {}}',
    "allowed_evidence": '{"core.EA": "3.5"}',
    "rule_results": "[]",
    "context_results": "[]",
    "required_result": '{"required_evidence": {}, "unavailable_paths": []}',
    "interpretation_plan": '{"entries": []}',
}

V11_NAMES = {
    "summary": "구조적 요약표",
    "allowed_evidence": "사용 가능한 근거 지표",
    "rule_results": "해석 규칙 판단 결과",
    "context_results": "전문 지식 검색 결과",
    "required_result": "필수 근거 추출 결과",
    "interpretation_plan": "서버 검증 해석 계획",
}


def test_A_v11_requires_exactly_six_inputs():
    assert len(V11_ARGS) == 6
    text = build_user_prompt(version=11, **V11_ARGS)
    positions = [text.index(h) for h in V11_HEADINGS]
    assert positions == sorted(positions)
    for key, value in V11_ARGS.items():
        assert value in text


@pytest.mark.parametrize("field", list(V11_ARGS))
@pytest.mark.parametrize(
    "bad",
    [None, "", "   ", "\n\t", 0, 1, True, b"{}", {}, [], {"a": 1}, ["x"]],
    ids=lambda v: repr(v),
)
def test_A_v11_rejects_missing_empty_or_wrong_type(field, bad):
    kwargs = dict(V11_ARGS)
    kwargs[field] = bad
    with pytest.raises(ValueError, match=f"v11 보고서 프롬프트에는 {V11_NAMES[field]}"):
        build_user_prompt(version=11, **kwargs)


@pytest.mark.parametrize("field", [f for f in V11_ARGS if f != "summary"])
def test_A_v11_rejects_omitted_keyword(field):
    kwargs = dict(V11_ARGS)
    kwargs.pop(field)
    with pytest.raises(ValueError, match=V11_NAMES[field]):
        build_user_prompt(version=11, **kwargs)


@pytest.mark.parametrize("version", [True, 11.0, "11", 0, 17])
def test_A_version_type_must_be_int(version):
    with pytest.raises(ValueError, match="지원하지 않는 보고서 프롬프트 버전입니다"):
        build_user_prompt(version=version, **V11_ARGS)


def test_A_v11_passes_interpretation_plan_verbatim():
    plan = json.dumps({"entries": [{"policy_id": "P", "guidance": "검토 문장"}]}, ensure_ascii=False, indent=2)
    text = build_user_prompt(version=11, **{**V11_ARGS, "interpretation_plan": plan})
    assert section_json(text, "[서버 검증 해석 계획]") == json.loads(plan)
    assert "[서버 검증 해석 계획]\n" + plan in text


def test_A_v10_does_not_include_plan():
    kwargs = {k: v for k, v in V11_ARGS.items() if k != "interpretation_plan"}
    text = build_user_prompt(version=10, **kwargs)
    assert "[서버 검증 해석 계획]" not in text
    assert "[필수 근거 추출 결과]" in text


# ===========================================================================
# B. 보고서 생성 흐름
# ===========================================================================

def test_B_v11_success_on_synthetic_summary():
    data = v11_inputs(load_summary())
    result = data["result"]
    assert result.promptVersion == "v11"
    assert result.model == settings().model
    assert result.content == NORMAL_CONTENT

    assert len(data["allowed"]) == 180
    assert len(data["rules"]) == 5
    assert len(data["contexts"]) == 3
    assert data["required"]["unavailable_paths"] == []
    assert data["required"]["required_evidence"] == REQUIRED
    for path, value in REQUIRED.items():
        assert type(data["required"]["required_evidence"][path]) is type(value)
    assert len(data["plan"]["entries"]) == 3


def test_B_v11_user_prompt_sections_in_order():
    user = v11_inputs(load_summary())["user"]
    positions = [user.index(h) for h in V11_HEADINGS]
    assert positions == sorted(positions)
    assert section_json(user, "[구조적 요약표]") == load_summary()


def test_B_v11_plan_in_prompt_equals_validated_reference_plan():
    data = v11_inputs(load_summary())
    assert data["plan"] == reference_plan(data["allowed"])
    ids = [e["policy_id"] for e in data["plan"]["entries"]]
    assert ids == ["CONTROL_POLICY_001", "CONTROL_POLICY_002", "CONTROL_POLICY_003"]


def test_B_v11_rule_and_context_results_are_refined():
    data = v11_inputs(load_summary())
    allowed = data["allowed"]
    for item in data["rules"] + data["contexts"]:
        assert "unavailable_indicators" in item
        assert "excluded_indicators" in item
        for path, value in item["evidence"].items():
            assert path in allowed and allowed[path] == value
            assert type(allowed[path]) is type(value)
    matched = {r["rule_id"]: r["matched"] for r in data["rules"]}
    assert matched == {
        "CONTROL_001": False, "CONTROL_002": False, "CONTROL_003": False,
        "CONTROL_004": False, "CONTROL_005": True,
    }


class Spy:
    def __init__(self, monkeypatch, module, name):
        self.calls = []
        real = getattr(module, name)

        def wrapper(*args, **kwargs):
            self.calls.append((args, kwargs))
            return real(*args, **kwargs)

        monkeypatch.setattr(module, name, wrapper)


def test_B_v11_calls_filter_consistency_and_integrity_once(monkeypatch):
    spies = {
        name: Spy(monkeypatch, report_interpretation, name)
        for name in (
            "filter_control_plan_evidence",
            "build_control_interpretation_plan",
            "validate_control_plan_evidence_consistency",
            "validate_control_plan_integrity",
        )
    }
    collect = Spy(monkeypatch, report_evidence, "collect_required_evidence")
    data = v11_inputs(load_summary())

    # v11_inputs 내부의 기대값 계산(_required_for)도 filter/collect를 한 번씩 부른다.
    assert len(spies["filter_control_plan_evidence"].calls) == 2
    assert len(collect.calls) == 2
    # 무결성 검증이 기준 계획을 다시 만들므로 build는 2회(생성 1 + 검증 내부 1)
    assert len(spies["build_control_interpretation_plan"].calls) == 2
    assert len(spies["validate_control_plan_evidence_consistency"].calls) == 1
    assert len(spies["validate_control_plan_integrity"].calls) == 1

    consistency = spies["validate_control_plan_evidence_consistency"].calls[0][1]
    assert consistency["allowed_evidence"] == data["allowed"]
    assert consistency["required_result"] == data["required"]
    assert consistency["interpretation_plan"] == data["plan"]
    integrity = spies["validate_control_plan_integrity"].calls[0][1]
    assert integrity["interpretation_plan"] == data["plan"]


@pytest.mark.parametrize("version", [7, 8, 9, 10])
def test_B_v11_only_steps_not_used_by_earlier_versions(monkeypatch, version):
    spies = {
        name: Spy(monkeypatch, report_interpretation, name)
        for name in (
            "filter_control_plan_evidence",
            "build_control_interpretation_plan",
            "validate_control_plan_evidence_consistency",
            "validate_control_plan_integrity",
        )
    }
    v11_rule = Spy(monkeypatch, report, "prepare_v11_rule_results")
    v11_ctx = Spy(monkeypatch, report, "prepare_v11_context_results")
    result, fake = run(load_summary(), [output()], version=version)
    assert result.promptVersion == f"v{version}"
    assert all(not spy.calls for spy in spies.values())
    assert not v11_rule.calls and not v11_ctx.calls
    assert "[서버 검증 해석 계획]" not in fake.last_user


def test_B_v11_filter_applies_only_to_v11():
    summary = set_core(load_summary(), "core.EA", "abc")
    _, fake7 = run(summary, [output({"core.R": 22})], version=7)
    assert section_json(fake7.last_user, "[사용 가능한 근거 지표]")["core.EA"] == "abc"

    data = v11_inputs(summary)
    assert "core.EA" not in data["allowed"]
    assert "core.EA" in data["required"]["unavailable_paths"]


@pytest.mark.parametrize("version", range(1, 11))
def test_B_existing_versions_generate_normally(version):
    result, fake = run(load_summary(), [output()], version=version)
    assert result.promptVersion == f"v{version}"
    assert fake.calls == 1
    if version >= 7:
        assert "[해석 규칙 판단 결과]" in fake.last_user
    else:
        assert "[해석 규칙 판단 결과]" not in fake.last_user
    assert ("[필수 근거 추출 결과]" in fake.last_user) is (version == 10)


@pytest.mark.parametrize("version", range(1, 12))
def test_B_unknown_evidence_rejected_without_retry_all_versions(version):
    error, fake = run_error(load_summary(), [output({"core.NOPE": 1}), output()], version=version)
    assert (error.status_code, error.code) == (502, "OUTPUT_CHECK_FAILED")
    assert fake.calls == 1


@pytest.mark.parametrize("version", range(1, 12))
def test_B_null_evidence_policy_by_version(version):
    summary = load_summary()
    summary["core"]["EBPer"] = None
    scores = dict(REQUIRED)
    scores["core.EBPer"] = None
    if version < 7:
        result, _ = run(summary, [output(scores)], version=version)
        assert result.promptVersion == f"v{version}"
    else:
        error, fake = run_error(summary, [output(scores)], version=version)
        assert error.code == "OUTPUT_CHECK_FAILED" and fake.calls == 1


RAG_STEPS = [
    (report, "evaluate_control"),
    (report, "retrieve_control_context"),
    (report, "prepare_v11_rule_results"),
    (report, "prepare_v11_context_results"),
    (report_evidence, "load_control_evidence_policy"),
    (report_evidence, "collect_required_evidence"),
    (report_interpretation, "load_control_interpretation_policy"),
    (report_retriever, "load_context_knowledge"),
    (report_interpretation, "build_control_interpretation_plan"),
    (report_interpretation, "validate_control_plan_evidence_consistency"),
    (report_interpretation, "validate_control_plan_integrity"),
]


@pytest.mark.parametrize("module,name", RAG_STEPS, ids=[n for _, n in RAG_STEPS])
@pytest.mark.parametrize("exc", [RuntimeError, ValueError, KeyError, TypeError])
def test_B_rag_step_failure_returns_error_without_llm(monkeypatch, module, name, exc):
    def boom(*args, **kwargs):
        raise exc("민감한-원문-T9")

    monkeypatch.setattr(module, name, boom)
    built = Spy(monkeypatch, report, "build_user_prompt")
    error, fake = run_error(load_summary(), [output(), output()])
    assert (error.status_code, error.code) == (500, "RAG_PREPARATION_FAILED")
    assert error.message == "보고서 생성에 필요한 전문 지식을 준비하지 못했습니다."
    assert fake.calls == 0 and len(fake.script) == 2
    assert built.calls == []


def _tampered_plan_factory(monkeypatch, mutate):
    real = report_interpretation.build_control_interpretation_plan
    state = {"n": 0}

    def tampered(*args, **kwargs):
        plan = real(*args, **kwargs)
        state["n"] += 1
        if state["n"] == 1:  # 보고서 생성에 쓰이는 첫 계획만 변조, 무결성 검증의 기준 계획은 정상
            mutate(plan)
        return plan

    monkeypatch.setattr(report_interpretation, "build_control_interpretation_plan", tampered)


@pytest.mark.parametrize(
    "mutate",
    [
        lambda p: p["entries"][1]["condition_results"][0].__setitem__("matched", True),
        lambda p: p["entries"][1]["condition_results"][0].__setitem__("guidance", "조건 충족"),
        lambda p: p["entries"][0]["review_requirements"].append("추가 검토"),
        lambda p: p["entries"][2]["normative_policy"].__setitem__("thresholds_available", True),
        lambda p: p["entries"].pop(),
        lambda p: p.__setitem__("extra", 1),
    ],
    ids=["matched", "guidance", "review", "normative", "entry_removed", "extra_key"],
)
def test_B_tampered_plan_detected_before_llm(monkeypatch, mutate):
    _tampered_plan_factory(monkeypatch, mutate)
    error, fake = run_error(load_summary(), [output()])
    assert error.code == "RAG_PREPARATION_FAILED"
    assert fake.calls == 0


@pytest.mark.parametrize(
    "mutate",
    [
        lambda p: p["entries"][0]["evidence"].__setitem__("core.EA", 3.5),
        lambda p: p["entries"][0]["evidence"].__setitem__("core.EA", "9"),
        lambda p: p["entries"][2]["evidence"].pop("core.R"),
    ],
    ids=["type_changed", "value_changed", "evidence_removed"],
)
def test_B_plan_evidence_tampering_detected_by_consistency_check(monkeypatch, mutate):
    _tampered_plan_factory(monkeypatch, mutate)
    consistency = Spy(monkeypatch, report_interpretation, "validate_control_plan_evidence_consistency")
    integrity = Spy(monkeypatch, report_interpretation, "validate_control_plan_integrity")
    error, fake = run_error(load_summary(), [output()])
    assert error.code == "RAG_PREPARATION_FAILED"
    assert fake.calls == 0
    assert len(consistency.calls) == 1
    assert integrity.calls == []  # 일관성 검증 단계에서 이미 중단


def test_B_invalid_json_value_in_summary_is_422_without_llm():
    summary = load_summary()
    summary["core"]["EA"] = float("nan")
    error, fake = run_error(summary, [output()])
    assert (error.status_code, error.code) == (422, "INVALID_SUMMARY")
    assert fake.calls == 0


# ===========================================================================
# C. 비정상 근거 및 결측 처리
# ===========================================================================

NONNEG_OK = [0, "0", 0.0, "0.0", 3, "3.5", 0.57, " 2 ", "+1", "-0"]
NONNEG_BAD = [None, True, False, "abc", "", " ", "N/A", "-", -1, "-0.5", -0.1, "1e3", "3,5",
              "inf", {"value": 1}, [1]]
SIGNED_INT_OK = [-3, "-3", 0, "0", "+2", 4, -3.0, "-3.0"]
SIGNED_INT_BAD = [None, True, "abc", "", "N/A", "-3.5", 1.5, "1/2", {"v": -3}, [-3]]
COUNT_OK = [22, "22", 0, "0", 22.0]
COUNT_BAD = [None, False, -1, "-1", 22.5, "22.5", "abc", "", {"n": 22}, [22]]

ACCEPTANCE = []
for _path in ("core.EA", "core.EB.left", "core.EB.right", "core.L"):
    ACCEPTANCE += [(_path, v, True) for v in NONNEG_OK] + [(_path, v, False) for v in NONNEG_BAD]
ACCEPTANCE += [("core.Adj D", v, True) for v in SIGNED_INT_OK]
ACCEPTANCE += [("core.Adj D", v, False) for v in SIGNED_INT_BAD]
ACCEPTANCE += [("core.R", v, True) for v in COUNT_OK] + [("core.R", v, False) for v in COUNT_BAD]


@pytest.mark.parametrize("path,value,usable", ACCEPTANCE, ids=[f"{p}={v!r}" for p, v, _ in ACCEPTANCE])
def test_C_control_value_acceptance_through_report_flow(path, value, usable):
    summary = set_core(load_summary(), path, value)
    data = v11_inputs(summary)
    required = data["required"]
    plan_entries = [e for e in data["plan"]["entries"] if path in e["required_paths"]]
    assert plan_entries

    # 객체·배열의 하위 경로는 어떤 경우에도 허용 근거에 남지 않는다.
    assert not any(p.startswith(path + ".") for p in data["allowed"])

    if usable:
        assert data["allowed"][path] == value and type(data["allowed"][path]) is type(value)
        assert required["required_evidence"][path] == value
        assert type(required["required_evidence"][path]) is type(value)
        assert path not in required["unavailable_paths"]
        for entry in plan_entries:
            assert entry["evidence"][path] == value
            assert path not in entry["unavailable_paths"]
    else:
        assert path not in data["allowed"]
        assert path not in required["required_evidence"]
        assert path in required["unavailable_paths"]
        for entry in plan_entries:
            assert path not in entry["evidence"]
            assert path in entry["unavailable_paths"]
        for item in data["rules"] + data["contexts"]:
            assert path not in item["evidence"]


@pytest.mark.parametrize("path", CONTROL_PATHS)
def test_C_missing_key_treated_as_unavailable(path):
    summary = set_core(load_summary(), path, None, delete=True)
    data = v11_inputs(summary)
    assert path not in data["allowed"]
    assert path in data["required"]["unavailable_paths"]
    for entry in data["plan"]["entries"]:
        if path in entry["required_paths"]:
            assert path in entry["unavailable_paths"]


@pytest.mark.parametrize("path", ["core.EA", "core.EB.left", "core.EB.right", "core.L", "core.R", "core.Adj D"])
@pytest.mark.parametrize("zero", [0, "0"])
def test_C_zero_is_valid_evidence_not_missing(path, zero):
    data = v11_inputs(set_core(load_summary(), path, zero))
    assert data["allowed"][path] == zero
    assert data["required"]["required_evidence"][path] == zero
    assert path not in data["required"]["unavailable_paths"]


@pytest.mark.parametrize("path", CONTROL_PATHS)
@pytest.mark.parametrize(
    "obj",
    [{"value": "3"}, {"left": "1", "right": "2"}, {"nested": {"deep": 1}}],
    ids=["value", "left_right", "nested"],
)
def test_C_object_indicator_subpaths_excluded(path, obj):
    summary = set_core(load_summary(), path, obj)
    data = v11_inputs(summary)
    leaked = [p for p in data["allowed"] if p == path or p.startswith(path + ".")]
    assert leaked == []
    assert path in data["required"]["unavailable_paths"]
    # 하위 경로를 LLM이 근거로 돌려주면 차단된다.
    sub = path + "." + next(iter(obj))
    scores = {k: v for k, v in _required_for(summary).items()}
    scores[sub] = "3"
    error, fake = run_error(summary, [output(scores)])
    assert error.code == "OUTPUT_CHECK_FAILED" and fake.calls == 1


def test_C_partial_missing_success_and_marks_only_missing():
    summary = set_core(load_summary(), "core.L", "N/A")
    summary = set_core(summary, "core.EB.right", None)
    data = v11_inputs(summary)
    assert sorted(data["required"]["unavailable_paths"]) == ["core.EB.right", "core.L"]
    assert set(data["required"]["required_evidence"]) == set(CONTROL_PATHS) - {"core.EB.right", "core.L"}
    assert data["result"].promptVersion == "v11"


def test_C_all_required_missing_still_generates_with_other_evidence():
    summary = load_summary()
    for path in CONTROL_PATHS:
        set_core(summary, path, "N/A")
    data = v11_inputs(summary)
    assert data["required"]["required_evidence"] == {}
    assert sorted(data["required"]["unavailable_paths"]) == sorted(CONTROL_PATHS)
    for entry in data["plan"]["entries"]:
        assert entry["evidence"] == {}
        assert sorted(entry["unavailable_paths"]) == sorted(entry["required_paths"])
    assert len(data["allowed"]) == 180 - 6
    assert data["result"].promptVersion == "v11"


def test_C_no_usable_evidence_at_all_fails_without_llm():
    summary = {"core": {"EA": "abc", "Adj D": "-3.5", "EB": {"left": None, "right": -1},
                        "L": True, "R": {"n": 3}}}
    error, fake = run_error(summary, [output()])
    assert (error.status_code, error.code) == (502, "OUTPUT_CHECK_FAILED")
    assert "사용할 수 있는 근거 지표가 없습니다" in error.message
    assert fake.calls == 0


def test_C_only_null_summary_fails_without_llm():
    error, fake = run_error({"core": {"EA": None, "R": None}}, [output()])
    assert error.code == "OUTPUT_CHECK_FAILED" and fake.calls == 0


# ===========================================================================
# D. EB 조건 판단
# ===========================================================================

MISSING = object()

EB_CASES = [
    # left, right, matched, unavailable
    ("2", "1.5", False, []),
    (3, 1, False, []),
    ("0", "1.5", True, []),
    ("2", 0, True, []),
    (0, "0", True, []),
    (MISSING, "1.5", None, ["core.EB.left"]),
    (None, "1.5", None, ["core.EB.left"]),
    ("2", "abc", None, ["core.EB.right"]),
    (MISSING, "0", True, ["core.EB.left"]),
    ("0", None, True, ["core.EB.right"]),
    (MISSING, MISSING, None, ["core.EB.left", "core.EB.right"]),
    (None, "N/A", None, ["core.EB.left", "core.EB.right"]),
]


@pytest.mark.parametrize("left,right,matched,unavailable", EB_CASES)
def test_D_eb_condition_in_report_flow(left, right, matched, unavailable):
    summary = load_summary()
    for path, value in (("core.EB.left", left), ("core.EB.right", right)):
        if value is MISSING:
            set_core(summary, path, None, delete=True)
        else:
            set_core(summary, path, value)

    data = v11_inputs(summary)
    entry = next(e for e in data["plan"]["entries"] if e["knowledge_id"] == "CONTROL_CONTEXT_002")
    assert len(entry["condition_results"]) == 1
    result = entry["condition_results"][0]
    policy = eb_condition_policy()

    assert result["matched"] is matched
    expected_guidance = {True: policy["on_matched"], False: policy["on_not_matched"], None: policy["on_unknown"]}
    assert result["guidance"] == expected_guidance[matched]
    assert sorted(result["unavailable_paths"]) == sorted(unavailable)

    available_sides = {"core.EB.left", "core.EB.right"} - set(unavailable)
    assert set(result["evidence"]) == available_sides
    for path in available_sides:
        assert result["evidence"][path] == data["allowed"][path]
        assert type(result["evidence"][path]) is type(data["allowed"][path])

    item_matched = {i["path"]: i["matched"] for i in result["item_results"]}
    for path in unavailable:
        assert item_matched[path] is None

    # 조건·계획·필수 근거의 결측 경로가 서로 일치한다.
    eb_missing = sorted(p for p in data["required"]["unavailable_paths"] if p.startswith("core.EB."))
    assert eb_missing == sorted(unavailable)
    assert sorted(p for p in entry["unavailable_paths"] if p.startswith("core.EB.")) == sorted(unavailable)
    for path in available_sides:
        assert entry["evidence"][path] == result["evidence"][path]


# ===========================================================================
# E. v11 출력 검증
# ===========================================================================

def test_E_normal_output_passes():
    result, fake = run(load_summary(), [output()])
    assert result.promptVersion == "v11"
    assert [s.model_dump() for s in result.evidenceScores] == json.loads(output())["evidenceScores"]
    assert fake.calls == 1


def test_E_normal_output_split_across_sections_passes():
    sections = [
        {"section": "통제", "scores": [{"name": "core.EA", "value": "3.5"}, {"name": "core.Adj D", "value": "-3"}]},
        {"section": "EB", "scores": [{"name": "core.EB.left", "value": "2"}, {"name": "core.EB.right", "value": "1.5"}]},
        {"section": "Lambda", "scores": [{"name": "core.L", "value": 0.57}, {"name": "core.R", "value": 22},
                                         {"name": "specialIndices.CDI.score", "value": 5}]},
    ]
    result, _ = run(load_summary(), [output(sections=sections)])
    assert len(result.evidenceScores) == 3


def _expect_output_failure(raw: str, summary: dict | None = None, *, message: str | None = None):
    error, fake = run_error(summary or load_summary(), [raw, output()])
    assert (error.status_code, error.code) == (502, "OUTPUT_CHECK_FAILED")
    if message:
        assert message in error.message
    # 출력 검증 실패 시 LLM 재호출 없음
    assert fake.calls == 1 and len(fake.script) == 1
    return error


@pytest.mark.parametrize("path", CONTROL_PATHS)
def test_E_missing_available_required_blocked(path):
    scores = {k: v for k, v in REQUIRED.items() if k != path}
    _expect_output_failure(output(scores), message="필수 근거가 누락")


@pytest.mark.parametrize(
    "path,bad",
    [("core.EA", "3.50"), ("core.EA", "3.6"), ("core.Adj D", "-2"), ("core.EB.left", "2.0"),
     ("core.L", 0.58), ("core.R", 21)],
)
def test_E_changed_value_blocked(path, bad):
    _expect_output_failure(output({**REQUIRED, path: bad}), message="원본과 일치하지 않습니다")


@pytest.mark.parametrize(
    "path,bad",
    [("core.EA", 3.5), ("core.Adj D", -3), ("core.EB.right", 1.5), ("core.L", "0.57"),
     ("core.R", "22"), ("core.R", 22.0), ("core.R", True), ("core.EA", None),
     ("core.EA", {"value": "3.5"}), ("core.EA", ["3.5"])],
)
def test_E_changed_type_blocked(path, bad):
    _expect_output_failure(output({**REQUIRED, path: bad}))


def test_E_duplicate_in_same_section_blocked():
    sections = [{"section": "통제", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]
                 + [{"name": "core.EA", "value": "3.5"}]}]
    _expect_output_failure(output(sections=sections), message="중복")


def test_E_duplicate_across_sections_blocked():
    sections = [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]},
        {"section": "추가", "scores": [{"name": "core.R", "value": 22}]},
    ]
    _expect_output_failure(output(sections=sections), message="중복")


def test_E_duplicate_non_required_across_sections_blocked():
    sections = [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]
         + [{"name": "core.es", "value": 16}]},
        {"section": "추가", "scores": [{"name": "core.es", "value": 16}]},
    ]
    _expect_output_failure(output(sections=sections), message="중복")


@pytest.mark.parametrize("name", ["core.NOPE", "core.EB", "core", "EA", "core.ea", " core.EA", "core.Lambda"])
def test_E_nonexistent_evidence_blocked(name):
    _expect_output_failure(output({**REQUIRED, name: "3.5"}))


@pytest.mark.parametrize("path,bad", [("core.EA", "abc"), ("core.R", -1), ("core.Adj D", "-3.5"),
                                      ("core.L", True), ("core.EB.left", "N/A")])
def test_E_filtered_evidence_reuse_blocked(path, bad):
    summary = set_core(load_summary(), path, bad)
    scores = _required_for(summary)
    assert path not in scores
    _expect_output_failure(output({**scores, path: bad}), summary, message="사용 불가능한 근거")


@pytest.mark.parametrize("path", CONTROL_PATHS)
def test_E_real_missing_vs_llm_omission(path):
    # 실제 결측이면 생략해도 통과
    missing_summary = set_core(load_summary(), path, "N/A")
    scores = _required_for(missing_summary)
    assert path not in scores
    result, fake = run(missing_summary, [output(scores)])
    assert result.promptVersion == "v11" and fake.calls == 1

    # 값이 있는데 LLM이 생략하면 차단
    omitted = {k: v for k, v in REQUIRED.items() if k != path}
    _expect_output_failure(output(omitted), message="필수 근거가 누락")


INTERNAL_PATH_MENTIONS = [
    "core.EA", "core.Adj D", "core.EB", "core.EB.left", "core.EB.right", "core.L", "core.Lambda", "core.R",
    "specialIndices.CDI.score", "core.es", "mediation.X+%", "selfPerception.3r+(2)/R",
]


@pytest.mark.parametrize("path", INTERNAL_PATH_MENTIONS)
@pytest.mark.parametrize("template", ["{p}", "{p}는 3.5입니다.", "({p})", "`{p}`", "값({p}=3.5)"])
def test_E_internal_path_in_content_blocked(path, template):
    content = NORMAL_CONTENT + "\n" + template.format(p=path)
    _expect_output_failure(output(content=content), message="내부 지표 경로")


def test_E_unavailable_path_mention_blocked():
    summary = set_core(load_summary(), "core.EA", "N/A")
    content = NORMAL_CONTENT + " core.EA 값은 제공되지 않았습니다."
    _expect_output_failure(output(_required_for(summary), content=content), summary, message="내부 지표 경로")


@pytest.mark.parametrize(
    "identifier",
    ["CONTROL_001", "CONTROL_005", "CONTROL_CONTEXT_002", "CONTROL_POLICY_003", "CONTROL_CONDITION_001",
     "control_context_001", "Control_Policy_1"],
)
def test_E_internal_identifier_blocked(identifier):
    content = NORMAL_CONTENT + f"\n근거: {identifier}에 따른 검토."
    _expect_output_failure(output(content=content), message="내부 식별자")


INTERNAL_FIELDS = [
    "evidenceScores", "required_evidence", "required_paths", "unavailable_paths", "unavailable_indicators",
    "excluded_indicators", "condition_results", "item_results", "review_requirements", "interpretation_limits",
    "normative_policy", "unavailable_policy", "clinical_review_status", "automatic_normative_interpretation",
    "response_count_thresholds_available", "thresholds_available", "review_required", "verification_status",
    "source_verified", "knowledge_id", "rule_id", "policy_id", "condition_id", "matched", "promptVersion",
]


@pytest.mark.parametrize("field", INTERNAL_FIELDS)
def test_E_internal_field_name_blocked(field):
    content = NORMAL_CONTENT + f"\n{field} 항목을 확인했습니다."
    _expect_output_failure(output(content=content), message="내부 필드명")


@pytest.mark.parametrize(
    "sentence",
    [
        "EA(3.5)와 Adj D(-3)를 함께 검토합니다.",
        "EB는 2:1.5로 기록되었습니다.",
        "Lambda는 0.57이며 L 값으로 표기됩니다.",
        "R=22개의 반응이 기록되었습니다.",
        "CDI 점수는 5이고 S-CON 결과도 함께 확인합니다.",
        "X+%, X-%, WDA%와 3r+(2)/R, W:M, FC:CF+C, a:p 비율을 언급합니다.",
        "Adj es는 12, es는 16, D는 -4입니다.",
        "통제(control) 영역과 스트레스 내성을 다룹니다.",
        "검토 결과 0.57, 1.5, -3, 3.5 같은 수치를 그대로 인용합니다.",
        "EB.left와 EB.right처럼 표기된 구성값을 구분합니다.",
        "core 영역이라는 표현은 사용하지 않습니다.",
        "일치(matching) 여부는 서버 판단을 따릅니다.",
        "규칙 판단 결과가 충족되지 않았다고 해서 반대 결론을 내리지 않습니다.",
    ],
)
def test_E_normal_clinical_wording_allowed(sentence):
    result, fake = run(load_summary(), [output(content=NORMAL_CONTENT + "\n" + sentence)])
    assert result.promptVersion == "v11" and fake.calls == 1


@pytest.mark.parametrize(
    "raw,message",
    [
        (output(content=""), "본문이 비어"),
        (output(content="   \n\t"), "본문이 비어"),
        (output(sections=[{"section": "", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]}]),
         "영역 이름이 비어"),
        (output(sections=[{"section": "  ", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]}]),
         "영역 이름이 비어"),
        (output(sections=[{"section": "통제", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]
                           + [{"name": " ", "value": 1}]}]), "지표 이름이 비어"),
        (output(sections=[{"section": "통제", "scores": [{"name": k, "value": v} for k, v in REQUIRED.items()]
                           + [{"name": "", "value": 1}]}]), "지표 이름이 비어"),
    ],
    ids=["content_empty", "content_blank", "section_empty", "section_blank", "name_blank", "name_empty"],
)
def test_E_empty_fields_blocked(raw, message):
    _expect_output_failure(raw, message=message)


@pytest.mark.parametrize(
    "raw,message",
    [
        ("not json", "올바른 JSON 형식이 아닙니다"),
        ("{", "올바른 JSON 형식이 아닙니다"),
        ('{"content": "x", "evidenceScores": [] ', "올바른 JSON 형식이 아닙니다"),
        ("[]", "데이터 구조가 올바르지 않습니다"),
        ('"text"', "데이터 구조가 올바르지 않습니다"),
        ('{"content": "x"}', "데이터 구조가 올바르지 않습니다"),
        ('{"evidenceScores": []}', "데이터 구조가 올바르지 않습니다"),
        ('{"content": "x", "evidenceScores": []}', "데이터 구조가 올바르지 않습니다"),
        ('{"content": "x", "evidenceScores": [{"section": "a", "scores": []}]}', "데이터 구조가 올바르지 않습니다"),
        ('{"content": 1, "evidenceScores": [{"section": "a", "scores": [{"name": "core.R", "value": 22}]}]}',
         "데이터 구조가 올바르지 않습니다"),
        ('{"content": "x", "evidenceScores": [{"section": "a", "scores": [{"name": "core.R"}]}]}',
         "데이터 구조가 올바르지 않습니다"),
        ('{"content": "x", "evidenceScores": {"section": "a"}}', "데이터 구조가 올바르지 않습니다"),
    ],
)
def test_E_invalid_json_or_schema(raw, message):
    _expect_output_failure(raw, message=message)


@pytest.mark.parametrize("raw", ["", "   "])
def test_E_blank_llm_text_blocked(raw):
    _expect_output_failure(raw, message="빈 보고서")


def test_E_validator_called_with_prompt_inputs(monkeypatch):
    calls = Spy(monkeypatch, report, "validate_v11_report_output")
    legacy = Spy(monkeypatch, report, "validate_evidence_scores")
    data = v11_inputs(load_summary())
    assert len(calls.calls) == 1 and legacy.calls == []
    args = calls.calls[0][0]
    assert args[1] == data["allowed"]
    assert args[2] == data["required"]


def test_E_validator_direct_required_unavailable_conflict():
    # required_result의 결측 경로를 LLM이 반환하면(허용 목록에 있다고 가정해도) 차단된다.
    out = LLMReportOutput.model_validate(json.loads(output({"core.R": 22, "core.EA": "3.5"})))
    with pytest.raises(ReportError, match="결측된 필수 근거"):
        validate_v11_report_output(
            out,
            {"core.R": 22, "core.EA": "3.5"},
            {"required_evidence": {"core.R": 22}, "unavailable_paths": ["core.EA"]},
        )


# ===========================================================================
# F. 실제 보고서 API 계층
# ===========================================================================

def http_client(monkeypatch, script, version: int | None = None):
    if version is not None:
        pin_app_report_prompt(monkeypatch, version)
    s = settings()
    fake = FakeClient(s, script=list(script))
    return TestClient(create_app(s, fake)), fake


def post(client, summary=None, exam_id=11):
    return client.post(DRAFT_URL, json={"examId": exam_id, "summary": summary or load_summary()})


def test_F_v7_api_does_not_use_v11_inputs(monkeypatch):
    # 기본 앱(v12)은 test_report_default_v12.py에서 확인한다
    client, fake = http_client(monkeypatch, [output()], version=7)
    response = post(client)
    assert response.status_code == 200
    body = response.json()
    assert set(body) == {"content", "evidenceScores", "model", "promptVersion", "usage"}
    assert body["promptVersion"] == "v7"
    assert "[해석 규칙 판단 결과]" in fake.last_user
    assert "[서버 검증 해석 계획]" not in fake.last_user
    assert "[필수 근거 추출 결과]" not in fake.last_user
    assert fake.calls == 1


def test_F_v11_api_success(monkeypatch):
    client, fake = http_client(monkeypatch, [output()], version=11)
    response = post(client)
    assert response.status_code == 200
    body = response.json()
    assert set(body) == {"content", "evidenceScores", "model", "promptVersion", "usage"}
    assert body["promptVersion"] == "v11"
    assert body["model"] == settings().model
    assert body["content"] == NORMAL_CONTENT
    assert body["evidenceScores"] == json.loads(output())["evidenceScores"]
    assert fake.calls == 1
    for heading in V11_HEADINGS:
        assert heading in fake.last_user


@pytest.mark.parametrize(
    "raw,code_message",
    [
        (output({k: v for k, v in REQUIRED.items() if k != "core.R"}), "필수 근거가 누락"),
        (output(content=NORMAL_CONTENT + " core.EA"), "내부 지표 경로"),
        (output(content=NORMAL_CONTENT + " CONTROL_CONTEXT_001"), "내부 식별자"),
        (output(content=NORMAL_CONTENT + " unavailable_paths"), "내부 필드명"),
        ("not json", "올바른 JSON 형식이 아닙니다"),
    ],
)
def test_F_v11_api_output_failure_structure(monkeypatch, raw, code_message):
    client, fake = http_client(monkeypatch, [raw, output()], version=11)
    response = post(client)
    assert response.status_code == 502
    body = response.json()
    assert set(body) == {"error"} and set(body["error"]) == {"code", "message"}
    assert body["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert code_message in body["error"]["message"]
    assert fake.calls == 1


def test_F_v11_api_rag_failure(monkeypatch):
    def boom(*args, **kwargs):
        raise RuntimeError("x")

    monkeypatch.setattr(report_interpretation, "validate_control_plan_integrity", boom)
    client, fake = http_client(monkeypatch, [output()], version=11)
    response = post(client)
    assert response.status_code == 500
    assert response.json() == {"error": {"code": "RAG_PREPARATION_FAILED",
                                         "message": "보고서 생성에 필요한 전문 지식을 준비하지 못했습니다."}}
    assert fake.calls == 0


@pytest.mark.parametrize("version", [7, 11])
def test_F_retry_then_success_counts_two_calls(monkeypatch, version):
    client, fake = http_client(monkeypatch, [RetryableLLMError("일시 오류"), output()], version=version)
    response = post(client)
    assert response.status_code == 200
    assert response.json()["promptVersion"] == f"v{version}"
    assert fake.calls == 2


@pytest.mark.parametrize("version", [7, 11])
def test_F_retry_exhausted_is_502(monkeypatch, version):
    client, fake = http_client(
        monkeypatch, [RetryableLLMError("a"), RetryableLLMError("b"), output()], version=version,
    )
    response = post(client)
    assert response.status_code == 502
    assert response.json() == {"error": {"code": "LLM_CALL_FAILED", "message": "AI 보고서 생성 요청에 실패했습니다."}}
    assert fake.calls == 2


@pytest.mark.parametrize("version", [7, 11])
def test_F_quota_exceeded_is_503(monkeypatch, version):
    client, fake = http_client(monkeypatch, [QuotaExceededError("q"), output()], version=version)
    response = post(client)
    assert response.status_code == 503
    assert response.json()["error"]["code"] == "QUOTA_EXCEEDED"
    assert fake.calls == 1


@pytest.mark.parametrize("version", [7, 11])
@pytest.mark.parametrize(
    "payload",
    [{"examId": 1, "summary": {}}, {"examId": 1, "summary": "x"}, {"examId": 1}],
    ids=["empty", "string", "missing"],
)
def test_F_invalid_summary_is_422(monkeypatch, version, payload):
    client, fake = http_client(monkeypatch, [output()], version=version)
    response = client.post(DRAFT_URL, json=payload)
    assert response.status_code == 422
    assert response.json() == {"error": {"code": "INVALID_SUMMARY", "message": "유효하지 않은 요약표입니다."}}
    assert fake.calls == 0


@pytest.mark.parametrize("version", [7, 11])
def test_F_no_usable_evidence_is_502_without_llm(monkeypatch, version):
    client, fake = http_client(monkeypatch, [output()], version=version)
    response = post(client, summary={"core": {"EA": None}})
    assert response.status_code == 502
    assert response.json()["error"]["code"] == "OUTPUT_CHECK_FAILED"
    assert fake.calls == 0


def test_F_no_network_attempts_in_this_module():
    assert NETWORK_ATTEMPTS == []
