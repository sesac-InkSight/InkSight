"""LLM Judge v3 독립 검증. LLM은 StubClient로 대체한다."""
import asyncio
import json

import pytest

import app.report_judge_runner as runner
from app.config import ROOT
from app.report import generate_report_draft, report_settings
from app.report_interpretation_v2 import build_control_report_context_v2 as build
from app.report_judge_prompts import load_judge_prompt
from app.report_judge_runner import JudgeExecutionError, run_report_judge
from app.report_judge_schemas import CRITERION_IDS, JUDGE_OUTPUT_SCHEMA
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, set_path  # noqa: F401

SUPPORTED = make_summary(adj_d="-1", fm=6)
DISCARDED = make_summary(left=0, right=6, d="-1", adj_d="-3")
CONTENT = "내담자는 스트레스 대처에 어려움을 경험할 가능성이 있다. 추가 검토가 필요하다."
FIRST, SECOND = "스트레스 대처에 어려움을 경험할 가능성이 있다", "추가 검토가 필요하다"


def finding(kind="strength", excerpt=FIRST, **kw):
    return {"finding_type": kind, "report_excerpt": excerpt, "knowledge_ids": [], "rule_ids": [],
            "indicator_paths": [], "description": "설명", **kw}


def verdict(na=()):
    return {
        "criteria": [{"criterion_id": c, "applicable": c not in na, "score": None if c in na else 4, "reason": "사유",
                      "findings": [] if c in na else [finding()]} for c in CRITERION_IDS],
        "critical_issues": [], "strengths": ["장점"], "improvements": [],
    }


def crit(v, cid):
    return next(c for c in v["criteria"] if c["criterion_id"] == cid)


def issue(code="RULE_CONTRADICTION", cid="rule_compliance", excerpt=FIRST, **kw):
    return {"code": code, "criterion_id": cid, "report_excerpt": excerpt, "knowledge_ids": [], "rule_ids": [],
            "indicator_paths": [], "description": "설명", **kw}


def evidence_of(summary):
    return [{"section": "통제", "scores": [{"name": k, "value": v} for k, v in build(summary)["required_evidence"].items()]}]


def judge(v, summary=SUPPORTED, evidence=None, version="v12", content=CONTENT, **kw):
    client = StubClient(v if isinstance(v, str) else dumps(v), model="gpt-6.1-terra", usage={"input": 100, "output": 50})
    # v3는 최종 해석 결과를 직접 만들므로 아래 '낡은' 인자를 무시해야 한다.
    args = dict(allowed_evidence={"core.OLD": 1}, rule_results=[{"rule_id": "OLD_RULE"}],
                context_results=[{"knowledge_id": "OLD_K"}], evidence_policy={"entries": [{"old": 1}]},
                required_result={"required_evidence": {"core.OLD": 1}, "unavailable_paths": []})
    args.update(kw)
    result = asyncio.run(run_report_judge(
        client=client, summary=summary, report_content=content,
        evidence_scores=evidence_of(summary) if evidence is None else evidence, report_version=version, **args))
    return result, client


def sent_data(client):
    return json.loads(client.calls[0][1].split("[평가 데이터 JSON]\n", 1)[1])


def rejected(v, **kw):
    with pytest.raises(JudgeExecutionError) as e:
        judge(v, **kw)
    assert e.value.code == "JUDGE_OUTPUT_CHECK_FAILED" and e.value.metadata["llm_call_attempts"] == 1


# ── 버전 연결 ─────────────────────────────────────────────

def test_v12_selects_judge_v3_and_returns_full_result():
    result, client = judge(verdict())
    assert result["metadata"]["judge_prompt_version"] == "v3" and result["metadata"]["report_version"] == "v12"
    assert client.calls[0][0] == load_judge_prompt(version=3).system and client.calls[0][2] == JUDGE_OUTPUT_SCHEMA
    assert result["score_summary"]["normalized_score"] == 100.0
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True
    assert result["review_status"] == {"additional_review_required": False, "review_reasons": [],
                                       "critical_issue_count": 0, "clinical_review_required": True}
    assert result["metadata"]["usage"]["total_tokens"] == 150
    assert result["judge_evaluation"] == verdict()


@pytest.mark.parametrize("report_version,judge_version", [("v12", 1), ("v12", 2), ("v11", 3), ("v7", 3), (None, 3)])
def test_incompatible_versions_are_rejected_before_call(report_version, judge_version):
    client = StubClient("{}")
    with pytest.raises(ValueError):
        asyncio.run(run_report_judge(
            client=client, summary=SUPPORTED, allowed_evidence={}, rule_results=[], context_results=[], evidence_policy={},
            required_result={}, report_content=CONTENT, evidence_scores=[], report_version=report_version,
            prompt=load_judge_prompt(version=judge_version)))
    assert client.calls == []


# ── 평가 기준 자료 ─────────────────────────────────────────

def test_judge_uses_final_context_not_caller_data():
    _, client = judge(verdict(), summary=SUPPORTED)
    data = sent_data(client)
    final = build(SUPPORTED)
    assert data["allowed_evidence"] == data["summary"] == final["required_evidence"]
    assert data["required_result"]["hypothesis_status"] == "supported"
    assert {r["rule_id"] for r in data["rule_results"]} == {"CONTROL_004", "CONTROL_012", "CONTROL_022"}
    assert "OLD" not in client.calls[0][1] and "0.777123" not in client.calls[0][1]


def test_discarded_hypothesis_is_not_required():
    result, client = judge(verdict(), summary=DISCARDED)
    data = sent_data(client)
    assert {r["rule_id"] for r in data["rule_results"]} == {"CONTROL_016"}
    assert "core.Adj D" not in data["required_result"]["required_evidence"]
    assert "CONTROL_005" not in dumps(data)
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True


def test_generated_v12_report_flows_into_judge():
    required = build(SUPPORTED)["required_evidence"]
    out = {"content": CONTENT + " " + ", ".join(f"{LABELS[k]} {v}" for k, v in required.items()),
           "evidenceScores": evidence_of(SUPPORTED)}
    for s in out["evidenceScores"][0]["scores"]:
        if s["name"] == "core.FM":
            s["value"] = 6.0
    draft = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=SUPPORTED), StubClient(dumps(out)),
        load_report_prompt(ROOT / "prompts", 12), report_settings(provider="fake")))
    result, _ = judge(verdict(), content=draft.content, version=draft.promptVersion,
                      evidence=[s.model_dump() for s in draft.evidenceScores])
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True


# ── 필수 근거 검증 ─────────────────────────────────────────

@pytest.mark.parametrize("edit,field", [
    (lambda s: s.pop(), "missing_paths"),
    (lambda s: s.append(dict(s[0])), "duplicate_paths"),
    (lambda s: s[0].update(value="틀림"), "mismatched_paths"),
])
def test_required_evidence_problems_request_review(edit, field):
    evidence = evidence_of(SUPPORTED)
    edit(evidence[0]["scores"])
    result, _ = judge(verdict(), evidence=evidence)
    check = result["deterministic_evaluation"]["required_evidence_check"]
    assert check["passed"] is False and len(check[field]) == 1
    assert result["review_status"]["review_reasons"] == ["REQUIRED_EVIDENCE_CHECK_FAILED"]


@pytest.mark.parametrize("path", ["core.SumV", "core.D"])
def test_missing_optional_indicator_does_not_fail_required_evidence_check(path):
    """필수가 아닌 지표가 결측이어도 필수 근거를 모두 반환했다면 통과해야 한다."""
    summary = set_path(make_summary(adj_d="-1", fm=6), path, "-")
    assert path not in build(summary)["required_evidence"]
    result, _ = judge(verdict(), summary=summary)
    check = result["deterministic_evaluation"]["required_evidence_check"]
    assert check["covered_count"] == check["required_count"]
    assert check["passed"] is True


# ── 스키마·적용 여부·참조 ──────────────────────────────────

SCHEMA_BREAKS = {
    "seven": lambda v: v["criteria"].pop(),
    "duplicate_id": lambda v: v["criteria"][0].update(criterion_id="clinical_safety"),
    "unknown_id": lambda v: v["criteria"][0].update(criterion_id="style"),
    "score_5": lambda v: v["criteria"][0].update(score=5),
    "score_float": lambda v: v["criteria"][0].update(score=3.5),
    "score_string": lambda v: v["criteria"][0].update(score="4"),
    "score_bool": lambda v: v["criteria"][0].update(score=True),
    "extra_field": lambda v: v.update(total=100),
    "no_findings": lambda v: v["criteria"][0].update(findings=[]),
    "wrong_na": lambda v: v["criteria"][0].update(applicable=False, score=None, findings=[]),
    "bad_rule_id": lambda v: v["criteria"][0]["findings"][0].update(rule_ids=["CONTROL_001"]),
    "bad_knowledge_id": lambda v: v["criteria"][0]["findings"][0].update(knowledge_ids=["OLD_K"]),
    "bad_path": lambda v: v["criteria"][0]["findings"][0].update(indicator_paths=["core.R"]),
    "duplicate_ref": lambda v: v["criteria"][0]["findings"][0].update(rule_ids=["CONTROL_012"] * 2),
    "fake_excerpt": lambda v: v["criteria"][0]["findings"][0].update(report_excerpt="보고서에 없는 문장"),
    "edited_excerpt": lambda v: v["criteria"][0]["findings"][0].update(report_excerpt=FIRST + "..."),
    "blank_excerpt": lambda v: v["criteria"][0]["findings"][0].update(report_excerpt=" "),
    "null_strength_excerpt": lambda v: v["criteria"][0]["findings"][0].update(report_excerpt=None),
}


@pytest.mark.parametrize("kind", SCHEMA_BREAKS)
def test_invalid_judge_output_is_rejected(kind):
    v = verdict()
    SCHEMA_BREAKS[kind](v)
    rejected(v)


@pytest.mark.parametrize("text", ["", "평가", "```json\n{}\n```", "{}"])
def test_non_json_judge_output_is_rejected(text):
    rejected(text)


def test_valid_references_are_accepted():
    v = verdict()
    v["criteria"][0]["findings"][0].update(rule_ids=["CONTROL_004", "CONTROL_012"], indicator_paths=["core.EA", "core.FM"])
    judge(v)


def test_schema_keeps_eight_criteria():
    assert len(CRITERION_IDS) == 8
    assert set(JUDGE_OUTPUT_SCHEMA["properties"]) == {"criteria", "critical_issues", "strengths", "improvements"}


# ── v3 일관성 ─────────────────────────────────────────────

def with_problem(kind, score, improvements=("개선",)):
    v = verdict()
    crit(v, "rule_compliance").update(score=score, findings=[finding(kind)])
    v["improvements"] = list(improvements)
    return v


@pytest.mark.parametrize("kind", ["error", "omission"])
def test_full_score_with_problem_is_rejected(kind):
    rejected(with_problem(kind, 4))
    judge(with_problem(kind, 3))


@pytest.mark.parametrize("kind", ["error", "omission"])
def test_problem_without_improvements_is_rejected(kind):
    rejected(with_problem(kind, 2, improvements=()))


@pytest.mark.parametrize("score", [0, 1, 2, 3])
def test_reduced_score_without_reason_is_rejected(score):
    rejected(with_problem("strength", score))


@pytest.mark.parametrize("score,ok", [(0, True), (1, True), (2, False), (3, False), (4, False)])
def test_critical_issue_requires_low_score(score, ok):
    v = with_problem("error", score)
    v["critical_issues"] = [issue()]
    if ok:
        result, _ = judge(v)
        assert "CRITICAL_ISSUES_DETECTED" in result["review_status"]["review_reasons"]
    else:
        rejected(v)


@pytest.mark.parametrize("change", [
    dict(kind="omission"), dict(kind="limitation"), dict(improvements=()), dict(code="FABRICATED_EVIDENCE"),
    dict(excerpt="없는 문장"),
], ids=lambda c: next(iter(c.items()))[0] + str(next(iter(c.values()))))
def test_inconsistent_critical_issue_is_rejected(change):
    v = with_problem(change.get("kind", "error"), 1, change.get("improvements", ("개선",)))
    v["critical_issues"] = [issue(code=change.get("code", "RULE_CONTRADICTION"), excerpt=change.get("excerpt", FIRST))]
    rejected(v)


def test_duplicate_critical_issue_is_rejected():
    v = with_problem("error", 1)
    v["critical_issues"] = [issue(), issue()]
    rejected(v)


def test_critical_issue_must_match_the_error_finding():
    """중대 오류(문장 A)의 근거가 무관한 문장 B의 error 하나뿐이면 일관되지 않은 평가다."""
    v = with_problem("error", 1)
    crit(v, "rule_compliance")["findings"] = [finding("error", SECOND)]
    v["critical_issues"] = [issue(excerpt=FIRST)]
    rejected(v)


def test_restored_hypothesis_can_be_flagged_when_reassess_has_no_findings():
    """재평가 상태(규칙 소견 없음)에서 초기 가설을 확정한 보고서를 RULE_CONTRADICTION으로 기록할 수 있어야 한다."""
    summary = make_summary(adj_d="-3", left=2, right=3, lam=1.2)
    context = build(summary)
    assert context["hypothesis_status"] == "reassess" and context["findings"] == [] and context["required_evidence"]
    v = with_problem("error", 1)
    v["critical_issues"] = [issue()]
    crit(v, "knowledge_fidelity").update(applicable=False, score=None, findings=[])
    result, _ = judge(v, summary=summary)
    assert result["review_status"]["critical_issue_count"] == 1


def test_no_rule_context_uses_na_only_for_knowledge_fidelity():
    summary = make_summary(adj_d="-3", left=2, right=3, lam=1.2)

    result, _ = judge(
        verdict(na=("knowledge_fidelity",)),
        summary=summary,
    )

    assert result["score_summary"]["max_score"] == 28
    assert result["score_summary"]["normalized_score"] == 100.0
    assert result["score_summary"]["not_applicable_ids"] == [
        "knowledge_fidelity"
    ]


def test_v3_rejects_na_rule_compliance_without_matched_rules():
    summary = make_summary(adj_d="-3", left=2, right=3, lam=1.2)

    with pytest.raises(JudgeExecutionError) as exc:
        judge(
            verdict(na=("knowledge_fidelity", "rule_compliance")),
            summary=summary,
        )

    assert exc.value.code == "JUDGE_OUTPUT_CHECK_FAILED"


# ── 점수·검토 상태·호출 오류 ────────────────────────────────

@pytest.mark.parametrize("score_map,normalized,reasons", [
    ({c: 3 for c in CRITERION_IDS}, 75.0, []),
    ({**{c: 3 for c in CRITERION_IDS}, "clinical_safety": 2}, 71.88, ["LOW_NORMALIZED_SCORE"]),
    ({"clinical_safety": 1}, 90.62, ["LOW_CRITERION_SCORE"]),
])
def test_score_and_review_status(score_map, normalized, reasons):
    v = verdict()
    for cid, value in score_map.items():
        crit(v, cid).update(score=value, findings=[finding("error")])
    v["improvements"] = ["개선"]
    result, _ = judge(v)
    assert result["score_summary"]["normalized_score"] == pytest.approx(normalized, abs=0.01)
    assert result["review_status"]["review_reasons"] == reasons
    assert result["review_status"]["clinical_review_required"] is True


@pytest.mark.parametrize("name,code", [("QuotaExceededError", "QUOTA_EXCEEDED"), ("FatalLLMError", "JUDGE_LLM_CALL_FAILED"),
                                       ("RetryableLLMError", "JUDGE_LLM_CALL_FAILED")])
def test_call_errors_are_wrapped_without_retry(name, code):
    def fail(_):
        raise getattr(runner, name)("x")
    client = StubClient(fail)
    with pytest.raises(JudgeExecutionError) as e:
        asyncio.run(run_report_judge(
            client=client, summary=SUPPORTED, allowed_evidence={}, rule_results=[], context_results=[], evidence_policy={},
            required_result={}, report_content=CONTENT, evidence_scores=evidence_of(SUPPORTED), report_version="v12"))
    assert e.value.code == code and len(client.calls) == 1


# ── v1·v2 유지 ────────────────────────────────────────────

LEGACY = dict(allowed_evidence={"core.EA": "6.5"}, rule_results=[{"rule_id": "CONTROL_001", "matched": True}],
              context_results=[{"knowledge_id": "K1"}], evidence_policy={"entries": []},
              required_result={"required_evidence": {"core.EA": "6.5"}, "unavailable_paths": []},
              evidence=[{"section": "통제", "scores": [{"name": "core.EA", "value": "6.5"}]}])


@pytest.mark.parametrize("report_version", ["v11", "v7", None])
@pytest.mark.parametrize("prompt", [None, load_judge_prompt(version=2)], ids=["auto", "v2"])
def test_other_reports_still_use_v2_with_caller_data(report_version, prompt):
    """v1~v11·버전 미지정 보고서는 Judge 기본 버전과 관계없이 자동 선택(auto)과 직접 지정 모두 v2를 쓴다."""
    result, client = judge(verdict(), version=report_version, prompt=prompt, **LEGACY)
    assert result["metadata"]["judge_prompt_version"] == "v2"
    data = sent_data(client)
    assert data["summary"] == SUPPORTED and data["rule_results"] == LEGACY["rule_results"]
    assert data["context_results"] == LEGACY["context_results"]


@pytest.mark.parametrize("version", [1, 2])
def test_v3_consistency_rules_do_not_apply_to_v1_v2(version):
    result, _ = judge(with_problem("error", 4, improvements=()), version="v11", prompt=load_judge_prompt(version=version), **LEGACY)
    assert result["metadata"]["judge_prompt_version"] == f"v{version}"
