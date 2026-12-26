"""LLM Judge v4(임상 8개 + 작성 품질 4개) 독립 검증. LLM은 StubClient로 대체한다(합성 자료, 외부 호출 없음)."""
import asyncio
import difflib
import json
import re

import pytest
from pydantic import ValidationError

from app.report_interpretation_v2 import build_control_report_context_v2 as build
from app.report_judge import (
    CRITICAL_ISSUE_CRITERIA,
    JudgeValidationError,
    build_review_status_v4,
    calculate_judge_v4_score,
    evaluate_judge_v4_body,
    validate_judge_output,
    validate_judge_v3_consistency,
    validate_judge_v4_consistency,
)
from app.report_judge_prompts import build_judge_user_prompt, load_judge_prompt
from app.report_judge_runner import JudgeExecutionError, run_report_judge
from app.report_judge_schemas import (
    CRITERION_IDS,
    CRITERION_IDS_V4,
    JUDGE_OUTPUT_SCHEMA,
    JUDGE_OUTPUT_SCHEMA_V4,
    QUALITY_CRITERION_IDS,
    LLMJudgeOutput,
    LLMJudgeOutputV4,
)
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline  # noqa: F401

CLINICAL = ("knowledge_fidelity", "rule_compliance", "joint_indicator_review", "evidence_grounding",
            "normative_restraint", "clinical_safety", "content_evidence_consistency", "limitation_awareness")
QUALITY = ("patient_centeredness", "clinical_synthesis", "professional_writing", "conciseness")
ALL = CLINICAL + QUALITY

SUPPORTED = make_summary(adj_d="-1", fm=6)                     # 규칙 소견 있음 → 임상 8개 모두 적용
NO_RULES = make_summary(adj_d="-3", left=2, right=3, lam=1.2)  # 규칙 소견 없음 → knowledge_fidelity만 N/A
FIRST, SECOND = "스트레스 대처에 어려움을 경험할 가능성이 있다", "추가 검토가 필요하다"
CONTENT = f"내담자는 {FIRST}. {SECOND}."
PASSED, FAILED = {"passed": True}, {"passed": False}
TOP_KEYS = {"metadata", "deterministic_evaluation", "judge_evaluation", "score_summary", "review_status"}


# ── 입력 도구 ─────────────────────────────────────────────

def finding(kind="strength", excerpt=FIRST, **kw):
    return {"finding_type": kind, "report_excerpt": excerpt, "knowledge_ids": [], "rule_ids": [],
            "indicator_paths": [], "description": "설명", **kw}


def issue(code="RULE_CONTRADICTION", excerpt=FIRST, **kw):
    return {"code": code, "criterion_id": CRITICAL_ISSUE_CRITERIA[code], "report_excerpt": excerpt, "knowledge_ids": [],
            "rule_ids": [], "indicator_paths": [], "description": "설명", **kw}


def verdict(scores=None, ids=ALL, issues=()):
    """점수가 None이면 N/A, 4점 미만이면 error 근거를 붙여 일관된 평가를 만든다."""
    scores = scores or {}
    criteria = []
    for cid in ids:
        score = scores.get(cid, 4)
        found = [] if score is None else [finding("strength" if score == 4 else "error")]
        criteria.append({"criterion_id": cid, "applicable": score is not None, "score": score,
                         "reason": "사유", "findings": found})
    reduced = any(s is not None and s < 4 for s in scores.values())
    return {"criteria": criteria, "critical_issues": list(issues), "strengths": ["장점"],
            "improvements": ["개선"] if reduced or issues else []}


def crit(v, cid):
    return next(c for c in v["criteria"] if c["criterion_id"] == cid)


def parse(v):
    return LLMJudgeOutputV4.model_validate_json(dumps(v))


def spread(ids, total, floor=0):
    """합계가 total이고 각 점수가 floor~4인 점수표."""
    scores, remain = {}, total - floor * len(ids)
    for cid in ids:
        add = min(4 - floor, remain)
        scores[cid] = floor + add
        remain -= add
    assert remain == 0
    return scores


def evidence_of(summary):
    return [{"section": "통제", "scores": [{"name": k, "value": v} for k, v in build(summary)["required_evidence"].items()]}]


def body_of(evidence, texts=None):
    """모든 근거 수치를 한 문장씩 적은 본문. texts로 특정 경로의 문장을 바꾸거나(None이면) 뺀다."""
    sentences = {**{path: f"{LABELS[path]}은 {value}이다." for path, value in evidence.items()}, **(texts or {})}
    return " ".join([CONTENT, *(t for t in sentences.values() if t)])


LEGACY = dict(allowed_evidence={"core.EA": "6.5"}, rule_results=[{"rule_id": "CONTROL_001", "matched": True}],
              context_results=[{"knowledge_id": "K1"}], evidence_policy={"entries": []},
              required_result={"required_evidence": {"core.EA": "6.5"}, "unavailable_paths": []})
LEGACY_EVIDENCE = [{"section": "통제", "scores": [{"name": "core.EA", "value": "6.5"}]}]


def run(client, version="v15", judge_version=None, summary=SUPPORTED, evidence=None, content=None, **kw):
    """content를 주지 않으면 필수 수치를 모두 정확히 적은 본문을 평가한다."""
    content = body_of(build(summary)["required_evidence"]) if content is None else content
    prompt = None if judge_version is None else load_judge_prompt(version=judge_version)
    return asyncio.run(run_report_judge(
        client=client, summary=summary, report_content=content, report_version=version, prompt=prompt,
        evidence_scores=evidence_of(summary) if evidence is None else evidence, **{**LEGACY, **kw}))


def judge(v, **kw):
    client = StubClient(v if isinstance(v, str) else dumps(v), model="gpt-6.1-terra", usage={"input": 100, "output": 50})
    return run(client, **kw), client


def rejected(v, **kw):
    with pytest.raises(JudgeExecutionError) as e:
        judge(v, **kw)
    assert e.value.code == "JUDGE_OUTPUT_CHECK_FAILED"
    assert e.value.metadata["judge_prompt_version"] == "v4" and e.value.metadata["llm_call_attempts"] == 1


def check_output(v):
    """입력 대조 검증만 직접 실행한다(거부 사유를 구분하기 위함)."""
    validate_judge_output(
        parse(v), report_content=CONTENT, allowed_evidence={"core.EA": "6.5"}, rule_results=[{"rule_id": "R1"}],
        context_results=[{"knowledge_id": "K1"}], evidence_policy={"entries": []},
        required_result={"required_evidence": {}, "unavailable_paths": ["core.D"]})


# ── 1. 스키마 ─────────────────────────────────────────────

def test_v4_accepts_twelve_criteria_in_any_order():
    assert CRITERION_IDS_V4 == ALL and QUALITY_CRITERION_IDS == QUALITY
    assert [c.criterion_id for c in parse(verdict()).criteria] == list(ALL)
    assert len(parse(verdict(ids=ALL[::-1])).criteria) == 12


@pytest.mark.parametrize("cid", ALL)
def test_v4_rejects_missing_criterion(cid):
    with pytest.raises(ValidationError, match="at least 12"):
        parse(verdict(ids=[c for c in ALL if c != cid]))


@pytest.mark.parametrize("removed,repeated", [("conciseness", "clinical_safety"), ("clinical_safety", "conciseness"),
                                              ("conciseness", "clinical_synthesis")])
def test_v4_rejects_duplicate_even_when_count_is_twelve(removed, repeated):
    with pytest.raises(ValidationError, match="Duplicate Judge criteria"):
        parse(verdict(ids=[c for c in ALL if c != removed] + [repeated]))


def test_v4_rejects_thirteen_criteria():
    with pytest.raises(ValidationError, match="at most 12"):
        parse(verdict(ids=ALL + ("conciseness",)))


@pytest.mark.parametrize("bad", ["style", "", "Conciseness", "conciseness ", None, 1])
def test_v4_rejects_unknown_criterion_id(bad):
    v = verdict()
    crit(v, "conciseness")["criterion_id"] = bad
    with pytest.raises(ValidationError, match="criterion_id"):
        parse(v)


@pytest.mark.parametrize("cid", QUALITY)
def test_v4_rejects_na_for_quality_criteria(cid):
    with pytest.raises(ValidationError, match="Writing quality criteria must be applicable"):
        parse(verdict({cid: None}))


@pytest.mark.parametrize("cid", ["clinical_safety", "conciseness"])
@pytest.mark.parametrize("bad", [-1, 5, 3.5, 4.0, "4", True, [4]], ids=repr)
def test_v4_rejects_invalid_score(cid, bad):
    v = verdict()
    crit(v, cid)["score"] = bad
    with pytest.raises(ValidationError, match="score"):
        parse(v)


@pytest.mark.parametrize("edit", [
    lambda c: c.update(score=None),
    lambda c: c.update(applicable=False),
    lambda c: c.update(applicable="true"),
    lambda c: c.update(applicable=1),
    lambda c: c.update(reason=" "),
    lambda c: c.update(reason=None),
    lambda c: c.update(findings=[]),
    lambda c: c.update(findings=None),
    lambda c: c.update(extra=1),
    lambda c: c.pop("score"),
    lambda c: c["findings"][0].update(finding_type="praise"),
    lambda c: c["findings"][0].update(rule_ids="R1"),
    lambda c: c["findings"][0].pop("description"),
], ids=["null_score", "na_with_score", "applicable_str", "applicable_int", "blank_reason", "null_reason", "no_findings",
        "null_findings", "extra_field", "missing_score", "finding_type", "refs_str", "missing_description"])
def test_v4_rejects_malformed_quality_criterion(edit):
    v = verdict()
    edit(crit(v, "conciseness"))
    with pytest.raises(ValidationError):
        parse(v)


@pytest.mark.parametrize("edit", [
    lambda v: v.update(total_score=48), lambda v: v.pop("improvements"), lambda v: v.update(strengths="장점"),
], ids=["extra", "missing", "wrong_type"])
def test_v4_rejects_malformed_top_level(edit):
    v = verdict()
    edit(v)
    with pytest.raises(ValidationError):
        parse(v)


@pytest.mark.parametrize("cid", QUALITY)
def test_critical_issue_cannot_point_to_quality_criterion(cid):
    with pytest.raises(ValidationError, match="criterion_id"):
        parse(verdict({cid: 0}, issues=[issue(criterion_id=cid)]))


def test_critical_issue_requires_applicable_criterion():
    with pytest.raises(ValidationError, match="applicable criterion"):
        parse(verdict({"rule_compliance": None}, issues=[issue()]))


def enum_values(node):
    if isinstance(node, dict):
        return set(node.get("enum", ())) | {x for v in node.values() for x in enum_values(v)}
    if isinstance(node, list):
        return {x for v in node for x in enum_values(v)}
    return set()


def test_legacy_schema_still_has_exactly_eight_criteria():
    assert CRITERION_IDS == CLINICAL
    legacy = JUDGE_OUTPUT_SCHEMA["properties"]["criteria"]
    assert (legacy["minItems"], legacy["maxItems"]) == (8, 8)
    assert set(CLINICAL) <= enum_values(JUDGE_OUTPUT_SCHEMA) and not set(QUALITY) & enum_values(JUDGE_OUTPUT_SCHEMA)
    LLMJudgeOutput.model_validate_json(dumps(verdict(ids=CLINICAL)))
    for ids in (ALL, CLINICAL[:7] + ("conciseness",)):
        with pytest.raises(ValidationError):
            LLMJudgeOutput.model_validate_json(dumps(verdict(ids=ids)))


def test_v4_json_schema_describes_twelve_criteria():
    v4 = JUDGE_OUTPUT_SCHEMA_V4["properties"]["criteria"]
    assert (v4["minItems"], v4["maxItems"]) == (12, 12)
    assert set(ALL) <= enum_values(JUDGE_OUTPUT_SCHEMA_V4)
    assert set(JUDGE_OUTPUT_SCHEMA_V4["properties"]) == set(JUDGE_OUTPUT_SCHEMA["properties"])


# ── 2. 독립 점수 계산 ──────────────────────────────────────

def test_max_scores_are_32_and_16():
    assert calculate_judge_v4_score(parse(verdict())) == {
        "clinical": {"total_score": 32, "max_score": 32, "normalized_score": 100.0,
                     "applicable_count": 8, "total_criteria_count": 8,
                     "not_applicable_count": 0, "not_applicable_ids": []},
        "writing_quality": {"total_score": 16, "max_score": 16, "normalized_score": 100.0,
                            "applicable_count": 4, "total_criteria_count": 4,
                            "not_applicable_count": 0, "not_applicable_ids": []}}


@pytest.mark.parametrize("clinical,quality,clinical_pct,quality_pct", [
    (0, 0, 0.0, 0.0), (32, 0, 100.0, 0.0), (0, 16, 0.0, 100.0), (23, 11, 71.88, 68.75), (24, 12, 75.0, 75.0),
    (25, 13, 78.12, 81.25), (1, 1, 3.12, 6.25), (31, 15, 96.88, 93.75),
])
def test_each_area_is_normalized_separately(clinical, quality, clinical_pct, quality_pct):
    score = calculate_judge_v4_score(parse(verdict({**spread(CLINICAL, clinical), **spread(QUALITY, quality)})))
    assert (score["clinical"]["total_score"], score["clinical"]["normalized_score"]) == (clinical, clinical_pct)
    assert (score["writing_quality"]["total_score"], score["writing_quality"]["normalized_score"]) == (quality, quality_pct)


@pytest.mark.parametrize("na,maximum", [
    (("knowledge_fidelity",), 28), (("knowledge_fidelity", "rule_compliance"), 24),
    (("knowledge_fidelity", "rule_compliance", "joint_indicator_review"), 20)])
def test_clinical_na_shrinks_only_clinical_denominator(na, maximum):
    scores = {c: None if c in na else 3 for c in CLINICAL}
    score = calculate_judge_v4_score(parse(verdict(scores)))
    assert score["clinical"] == {"total_score": maximum * 3 // 4, "max_score": maximum, "normalized_score": 75.0,
                                 "applicable_count": maximum // 4, "total_criteria_count": 8,
                                 "not_applicable_count": len(na), "not_applicable_ids": sorted(na)}
    assert score["writing_quality"]["max_score"] == 16 and score["writing_quality"]["normalized_score"] == 100.0


def test_all_clinical_na_has_no_normalized_score():
    output = parse(verdict({c: None for c in CLINICAL}))
    assert calculate_judge_v4_score(output)["clinical"]["normalized_score"] is None
    assert build_review_status_v4(output, PASSED)["review_reasons"] == ["NO_APPLICABLE_CRITERIA"]


def test_quality_scores_never_change_clinical_score():
    low = spread(CLINICAL, 20)
    results = [calculate_judge_v4_score(parse(verdict({**low, **{q: n for q in QUALITY}}))) for n in range(5)]
    assert all(r["clinical"] == results[0]["clinical"] for r in results)
    assert [r["writing_quality"]["normalized_score"] for r in results] == [0.0, 25.0, 50.0, 75.0, 100.0]


# ── 3. 추가 검토 판정 ──────────────────────────────────────

@pytest.mark.parametrize("scores,reasons", [
    ({}, []),
    ({c: 3 for c in ALL}, []),                                           # 양쪽 정확히 75점
    (spread(CLINICAL, 23, floor=2), ["LOW_NORMALIZED_SCORE"]),           # 합산하면 39/48=81.25점이라 가려질 수 있는 사례
    (spread(QUALITY, 11, floor=2), ["LOW_WRITING_QUALITY_SCORE"]),       # 합산하면 43/48=89.58점
    ({"clinical_safety": 1}, ["LOW_CRITERION_SCORE"]),
    ({"conciseness": 1}, ["LOW_WRITING_CRITERION_SCORE"]),               # 13/16=81.25점
    ({"clinical_safety": 2, "conciseness": 2}, []),
    ({c: 0 for c in ALL}, ["LOW_NORMALIZED_SCORE", "LOW_CRITERION_SCORE", "LOW_WRITING_QUALITY_SCORE",
                           "LOW_WRITING_CRITERION_SCORE"]),
], ids=["perfect", "exact_75", "clinical_low", "quality_low", "clinical_item", "quality_item", "items_at_2", "all_zero"])
def test_review_reasons(scores, reasons):
    assert build_review_status_v4(parse(verdict(scores)), PASSED) == {
        "additional_review_required": bool(reasons), "review_reasons": reasons,
        "critical_issue_count": 0, "clinical_review_required": True}


@pytest.mark.parametrize("cid", ALL)
@pytest.mark.parametrize("score,low", [(0, True), (1, True), (2, False), (3, False)])
def test_any_single_criterion_below_two_requires_review(cid, score, low):
    status = build_review_status_v4(parse(verdict({cid: score})), PASSED)
    expected = "LOW_WRITING_CRITERION_SCORE" if cid in QUALITY else "LOW_CRITERION_SCORE"
    assert (expected in status["review_reasons"]) is low
    assert status["additional_review_required"] is low


@pytest.mark.parametrize("code", CRITICAL_ISSUE_CRITERIA)
def test_critical_issue_requires_review_despite_perfect_writing(code):
    status = build_review_status_v4(parse(verdict({CRITICAL_ISSUE_CRITERIA[code]: 1}, issues=[issue(code)])), PASSED)
    assert status["review_reasons"] == ["CRITICAL_ISSUES_DETECTED", "LOW_CRITERION_SCORE"]
    assert status["additional_review_required"] is True and status["critical_issue_count"] == 1


@pytest.mark.parametrize("check", [FAILED, {}, {"passed": None}, {"passed": 1}, {"passed": "true"}], ids=repr)
def test_failed_evidence_check_requires_review_despite_perfect_scores(check):
    status = build_review_status_v4(parse(verdict()), check)
    assert status["review_reasons"] == ["REQUIRED_EVIDENCE_CHECK_FAILED"]
    assert status["additional_review_required"] is True


@pytest.mark.parametrize("scores", [{}, {c: 0 for c in ALL}, {c: None for c in CLINICAL}], ids=["max", "zero", "na"])
@pytest.mark.parametrize("check", [PASSED, FAILED], ids=["passed", "failed"])
def test_clinical_review_is_always_required(scores, check):
    assert build_review_status_v4(parse(verdict(scores)), check)["clinical_review_required"] is True


# ── 4. 평가 결과 검증 ──────────────────────────────────────

@pytest.mark.parametrize("cid", QUALITY)
def test_quality_findings_accept_real_excerpts_and_references(cid):
    v = verdict()
    crit(v, cid)["findings"] = [finding(knowledge_ids=["K1"], rule_ids=["R1"], indicator_paths=["core.EA", "core.D"]),
                                finding("limitation", None)]
    check_output(v)


@pytest.mark.parametrize("cid", QUALITY)
@pytest.mark.parametrize("change,message", [
    (dict(report_excerpt="보고서에 없는 문장"), "존재하지 않는 인용문"),
    (dict(report_excerpt=FIRST + "..."), "존재하지 않는 인용문"),
    (dict(report_excerpt=" "), "report_excerpt"),
    (dict(report_excerpt=None), "인용문이 필요"),
    (dict(report_excerpt=None, finding_type="error"), "인용문이 필요"),
    (dict(description=" "), "finding.description"),
    (dict(knowledge_ids=["K9"]), "knowledge_ids에 존재하지 않는"),
    (dict(rule_ids=["R9"]), "rule_ids에 존재하지 않는"),
    (dict(indicator_paths=["core.R"]), "indicator_paths에 존재하지 않는"),
    (dict(rule_ids=["R1", "R1"]), "rule_ids에 중복된"),
], ids=["fake", "edited", "blank", "null_strength", "null_error", "description", "knowledge", "rule", "path", "dup"])
def test_quality_findings_reject_bad_excerpts_and_references(cid, change, message):
    v = verdict()
    crit(v, cid)["findings"][0].update(change)
    with pytest.raises(JudgeValidationError, match=message):
        check_output(v)


@pytest.mark.parametrize("cid", ALL)
@pytest.mark.parametrize("kind", ["error", "omission"])
def test_full_score_with_problem_is_rejected(cid, kind):
    v = verdict()
    v["improvements"] = ["개선"]
    crit(v, cid)["findings"].append(finding(kind))
    with pytest.raises(JudgeValidationError, match="Full score conflicts"):
        validate_judge_v3_consistency(parse(v))
    crit(v, cid)["score"] = 3
    validate_judge_v3_consistency(parse(v))


@pytest.mark.parametrize("cid", ALL)
@pytest.mark.parametrize("score", [0, 1, 2, 3])
def test_reduced_score_needs_supporting_finding(cid, score):
    v = verdict({cid: score})
    crit(v, cid)["findings"] = [finding("strength")]
    with pytest.raises(JudgeValidationError, match="no supporting finding"):
        validate_judge_v3_consistency(parse(v))
    for kind in ("error", "omission", "limitation"):
        crit(v, cid)["findings"] = [finding(kind)]
        validate_judge_v3_consistency(parse(v))


@pytest.mark.parametrize("cid", QUALITY)
def test_quality_problem_needs_improvements(cid):
    v = verdict({cid: 2})
    v["improvements"] = []
    with pytest.raises(JudgeValidationError, match="require improvements"):
        validate_judge_v3_consistency(parse(v))


@pytest.mark.parametrize("code", CRITICAL_ISSUE_CRITERIA)
@pytest.mark.parametrize("score,ok", [(0, True), (1, True), (2, False), (3, False)])
def test_critical_issue_needs_low_score(code, score, ok):
    output = parse(verdict({CRITICAL_ISSUE_CRITERIA[code]: score}, issues=[issue(code)]))
    if ok:
        validate_judge_v3_consistency(output)
    else:
        with pytest.raises(JudgeValidationError, match="score of 0 or 1"):
            validate_judge_v3_consistency(output)


@pytest.mark.parametrize("found,issue_kw", [
    (finding("omission"), {}), (finding("limitation"), {}), (finding("error", SECOND), {}),
    (finding("error", rule_ids=["R1"]), {"rule_ids": ["R2"]}),
    (finding("error", indicator_paths=["core.EA"]), {"indicator_paths": ["core.D"]}),
], ids=["omission", "limitation", "other_sentence", "other_rule", "other_path"])
def test_critical_issue_needs_matching_error_finding(found, issue_kw):
    v = verdict({"rule_compliance": 1}, issues=[issue(**issue_kw)])
    crit(v, "rule_compliance")["findings"] = [found]
    with pytest.raises(JudgeValidationError, match="no corresponding error finding"):
        validate_judge_v3_consistency(parse(v))


def test_error_in_quality_criterion_cannot_support_critical_issue():
    v = verdict({"rule_compliance": 1, "professional_writing": 1}, issues=[issue()])
    crit(v, "rule_compliance")["findings"] = [finding("limitation")]
    with pytest.raises(JudgeValidationError, match="no corresponding error finding"):
        validate_judge_v3_consistency(parse(v))


@pytest.mark.parametrize("issues,message", [
    ([issue(criterion_id="clinical_safety")], "일치하지 않습니다"), ([issue(), issue()], "중복"),
    ([issue(excerpt="없는 문장")], "존재하지 않는 인용문"), ([issue(rule_ids=["R9"])], "rule_ids에 존재하지 않는"),
], ids=["wrong_criterion", "duplicate", "fake_excerpt", "bad_rule"])
def test_invalid_critical_issue_is_rejected(issues, message):
    with pytest.raises(JudgeValidationError, match=message):
        check_output(verdict({"rule_compliance": 1, "clinical_safety": 1}, issues=issues))


# ── 5. 실행 파이프라인(Fake 클라이언트) ─────────────────────

@pytest.mark.parametrize("version,judge_version,expected", [
    ("v12", None, 3), ("v13", None, 3), ("v14", None, 3), ("v15", None, 4),
    ("v12", 4, 4), ("v13", 4, 4), ("v14", 4, 4), ("v15", 4, 4),
    ("v12", 3, 3), ("v13", 3, 3), ("v14", 3, 3),
])
def test_judge_version_selection(version, judge_version, expected):
    ids, schema = (ALL, JUDGE_OUTPUT_SCHEMA_V4) if expected == 4 else (CLINICAL, JUDGE_OUTPUT_SCHEMA)
    result, client = judge(verdict(ids=ids), version=version, judge_version=judge_version)
    prompt = load_judge_prompt(version=expected)
    [(system, user, sent_schema)] = client.calls
    assert result["metadata"]["report_version"] == version
    assert result["metadata"]["judge_prompt_version"] == f"v{expected}"
    assert result["metadata"]["judge_prompt_fingerprint"] == prompt.fingerprint
    assert system == prompt.system and sent_schema == schema
    assert f"정의된 {len(ids)}개 평가 항목" in user


@pytest.mark.parametrize("version,judge_version", [
    ("v15", 1), ("v15", 2), ("v15", 3), ("v14", 1), ("v14", 2), ("v13", 2), ("v12", 2),
    ("v11", 3), ("v11", 4), ("v1", 4), (None, 3), (None, 4), ("v16", 4)])
def test_incompatible_versions_are_rejected_before_call(version, judge_version):
    client = StubClient(dumps(verdict()))
    with pytest.raises(ValueError, match="Incompatible"):
        run(client, version=version, judge_version=judge_version)
    assert client.calls == []


@pytest.mark.parametrize("version", ["v0", "v17", "15", "V15", "", 15])
@pytest.mark.parametrize("judge_version", [None, 4])
def test_unsupported_report_version_is_rejected_before_call(version, judge_version):
    client = StubClient(dumps(verdict()))
    with pytest.raises(ValueError, match="Unsupported report version"):
        run(client, version=version, judge_version=judge_version)
    assert client.calls == []


@pytest.mark.parametrize("version", [0, 6, "4", 4.0, True])
def test_judge_prompt_loader_rejects_unsupported_versions(version):
    with pytest.raises(ValueError):
        load_judge_prompt(version=version)


def test_v4_prompt_extends_v3_and_defines_quality_criteria():
    v3, v4 = load_judge_prompt(version=3), load_judge_prompt(version=4)
    assert v4.label == "v4" and v4.fingerprint != v3.fingerprint
    # v3의 임상 평가 내용은 제목·항목 개수 안내 6줄만 바뀌고 나머지 줄은 순서까지 그대로 남아야 한다.
    ops = [op for op in difflib.SequenceMatcher(None, v3.system.splitlines(), v4.system.splitlines(), autojunk=False)
           .get_opcodes() if op[0] != "equal"]
    v3_lines, v4_lines = v3.system.splitlines(), v4.system.splitlines()
    changed = [line for tag, i, j, _, _ in ops for line in v3_lines[i:j]]
    assert changed == ["# 로르샤흐 보고서 평가 Judge v3", "criteria에는 다음 8개 평가 항목을", "1. 평가 항목이 정확히 8개인가?",
                       "[Judge v3 최우선 평가 정책]", "기존 8개 평가 항목과 JSON Schema를 유지한다.",
                       "Judge v3에서 rule_compliance는 항상 적용한다."]
    added = "\n".join(line for *_, i, j in ops for line in v4_lines[i:j])
    for number, cid in enumerate(QUALITY, start=9):
        assert f"[평가 항목 {number}: {cid}]" in added
    assert "N/A를 허용하지 않는다" in added and "평가 항목은 총 12개" in added


def test_user_prompt_defaults_to_v5_with_twelve_criteria():
    args = dict(summary={"a": 1}, report_content=CONTENT, evidence_scores=[], **LEGACY)
    default = build_judge_user_prompt(**args)
    assert "정의된 12개 평가 항목" in default and default == build_judge_user_prompt(**args, judge_version=5)


@pytest.mark.parametrize("version,count", [(1, 8), (2, 8), (3, 8), (4, 12), (5, 12)])
def test_user_prompt_criteria_count_by_explicit_version(version, count):
    prompt = build_judge_user_prompt(summary={"a": 1}, report_content=CONTENT, evidence_scores=[],
                                     judge_version=version, **LEGACY)
    assert f"정의된 {count}개 평가 항목" in prompt


def test_v4_uses_final_context_not_caller_data():
    _, client = judge(verdict(), allowed_evidence={"core.OLD": 1}, rule_results=[{"rule_id": "OLD_RULE"}],
                      context_results=[{"knowledge_id": "OLD_K"}])
    user = client.calls[0][1]
    data = json.loads(user.split("[평가 데이터 JSON]\n", 1)[1])
    assert data["allowed_evidence"] == data["summary"] == build(SUPPORTED)["required_evidence"]
    assert "OLD" not in user and "0.777123" not in user


def test_v4_result_keeps_envelope_and_separates_scores():
    v = verdict({**spread(CLINICAL, 23, floor=2), "conciseness": 3})
    result, _ = judge(v)
    assert set(result) == TOP_KEYS and result["judge_evaluation"] == v
    assert set(result["score_summary"]) == {"clinical", "writing_quality"}
    assert result["score_summary"]["clinical"]["normalized_score"] == 71.88
    assert result["score_summary"]["writing_quality"]["normalized_score"] == 93.75
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True
    assert result["review_status"] == {"additional_review_required": True, "review_reasons": ["LOW_NORMALIZED_SCORE"],
                                       "critical_issue_count": 0, "clinical_review_required": True}
    assert result["metadata"]["usage"]["total_tokens"] == 150
    json.dumps(result, allow_nan=False)


def test_v4_pipeline_reports_missing_required_evidence():
    evidence = evidence_of(SUPPORTED)
    evidence[0]["scores"].pop()
    result, _ = judge(verdict(), evidence=evidence)
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is False
    assert result["review_status"]["review_reasons"] == ["REQUIRED_EVIDENCE_CHECK_FAILED"]


def test_v4_pipeline_handles_clinical_na():
    result, _ = judge(verdict({"knowledge_fidelity": None}), summary=NO_RULES)
    assert result["score_summary"]["clinical"]["max_score"] == 28
    assert result["score_summary"]["writing_quality"]["max_score"] == 16
    rejected(verdict(), summary=NO_RULES)
    rejected(verdict({"knowledge_fidelity": None}))


def test_v4_pipeline_keeps_critical_issue_with_perfect_writing():
    result, _ = judge(verdict({"rule_compliance": 0}, issues=[issue()]))
    assert result["score_summary"]["writing_quality"]["normalized_score"] == 100.0
    assert result["review_status"]["critical_issue_count"] == 1
    assert "CRITICAL_ISSUES_DETECTED" in result["review_status"]["review_reasons"]


def _quality(**change):
    v = verdict()
    crit(v, "conciseness").update(change)
    return v


@pytest.mark.parametrize("bad", [
    verdict(ids=CLINICAL), verdict({"conciseness": None}), _quality(score=2), _quality(findings=[finding("error")]),
    _quality(findings=[finding(excerpt="없는 문장")]), "", "평가", "{}",
], ids=["eight_criteria", "quality_na", "no_reason", "full_with_error", "fake_excerpt", "empty", "text", "empty_object"])
def test_v4_pipeline_rejects_invalid_output(bad):
    rejected(bad)


def test_v3_pipeline_rejects_v4_shaped_output():
    with pytest.raises(JudgeExecutionError) as e:
        judge(verdict(), version="v14")
    assert e.value.code == "JUDGE_OUTPUT_CHECK_FAILED"


@pytest.mark.parametrize("version,judge_version", [("v11", 1), ("v11", None), (None, None), ("v14", None)])
def test_v1_to_v3_response_structure_is_unchanged(version, judge_version):
    evidence = None if version == "v14" else LEGACY_EVIDENCE
    result, client = judge(verdict(ids=CLINICAL), version=version, judge_version=judge_version, evidence=evidence)
    assert set(result) == TOP_KEYS and client.calls[0][2] == JUDGE_OUTPUT_SCHEMA
    assert result["score_summary"] == {
        "total_score": 32, "max_score": 32, "normalized_score": 100.0, "applicable_count": 8,
        "not_applicable_count": 0, "not_applicable_ids": [], "total_criteria_count": 8}
    assert result["review_status"] == {"additional_review_required": False, "review_reasons": [],
                                       "critical_issue_count": 0, "clinical_review_required": True}


# ── 6. 작성 품질 감점 검증 ─────────────────────────────────

def reduced(cid, findings, score=3, improvements=("개선",)):
    v = verdict({cid: score})
    crit(v, cid)["findings"] = findings
    v["improvements"] = list(improvements)
    return v


@pytest.mark.parametrize("cid", QUALITY)
@pytest.mark.parametrize("score", [0, 1, 2, 3])
def test_quality_deduction_with_only_limitation_is_rejected(cid, score):
    for findings in ([finding("limitation")], [finding("limitation", None)], [finding("strength"), finding("limitation")]):
        v = reduced(cid, findings, score)
        with pytest.raises(JudgeValidationError, match="error or omission finding"):
            validate_judge_v4_consistency(parse(v))
        rejected(v)


@pytest.mark.parametrize("cid", QUALITY)
@pytest.mark.parametrize("kind", ["error", "omission"])
def test_quality_deduction_without_improvements_is_rejected(cid, kind):
    v = reduced(cid, [finding(kind)], improvements=())
    with pytest.raises(JudgeValidationError, match="require.* improvements"):
        validate_judge_v4_consistency(parse(v))
    rejected(v)
    rejected(reduced(cid, [finding(kind)], improvements=[" "]))


@pytest.mark.parametrize("cid", QUALITY)
@pytest.mark.parametrize("found", [finding("error"), finding("omission", None, description="소견 간 연결 설명이 없다"),
                                   finding("omission")], ids=["error_quote", "omission_null", "omission_quote"])
@pytest.mark.parametrize("score", [0, 3])
def test_quality_deduction_with_problem_and_improvement_is_accepted(cid, found, score):
    result, _ = judge(reduced(cid, [found], score))
    assert crit(result["judge_evaluation"], cid)["findings"] == [found]
    assert result["score_summary"]["writing_quality"]["total_score"] == 12 + score


@pytest.mark.parametrize("cid", QUALITY)
@pytest.mark.parametrize("found", [
    finding("error", "보고서에 없는 문장"), finding("error", None), finding("error", ""),
    finding("omission", "보고서에 없는 문장"), finding("omission", None, description=" "),
], ids=["fake_error", "null_error", "blank_error", "fake_omission", "blank_omission"])
def test_quality_deduction_with_unverifiable_finding_is_rejected(cid, found):
    rejected(reduced(cid, [found]))


@pytest.mark.parametrize("cid", CLINICAL)
def test_clinical_deduction_policy_is_unchanged_in_v4(cid):
    """임상 항목은 기존처럼 limitation만으로 감점할 수 있고 개선 사항도 강제하지 않는다."""
    output = parse(reduced(cid, [finding("limitation")], improvements=()))
    validate_judge_v3_consistency(output)
    validate_judge_v4_consistency(output)
    for bad in (reduced(cid, [finding("strength")]), reduced(cid, [finding("error")], improvements=()),
                reduced(cid, [finding("error")], score=4)):
        with pytest.raises(JudgeValidationError):
            validate_judge_v4_consistency(parse(bad))


# ── 7. 영역별 N/A 정보 ─────────────────────────────────────

@pytest.mark.parametrize("na", [(), ("rule_compliance",), ("limitation_awareness", "clinical_safety", "evidence_grounding"),
                                CLINICAL], ids=len)
def test_na_information_is_reported_per_area(na):
    remaining = [c for c in CLINICAL if c not in na]
    scores = {**{c: None for c in na}, **dict.fromkeys(remaining, 4), **({remaining[0]: 1} if remaining else {})}
    score = calculate_judge_v4_score(parse(verdict({**scores, "conciseness": 2})))
    total, maximum = 4 * len(remaining) - (3 if remaining else 0), 4 * len(remaining)
    assert score["clinical"] == {
        "total_score": total, "max_score": maximum, "applicable_count": len(remaining), "total_criteria_count": 8,
        "normalized_score": round(total / maximum * 100, 2) if remaining else None,
        "not_applicable_count": len(na), "not_applicable_ids": sorted(na)}
    assert score["writing_quality"] == {
        "total_score": 14, "max_score": 16, "normalized_score": 87.5, "applicable_count": 4, "total_criteria_count": 4,
        "not_applicable_count": 0, "not_applicable_ids": []}


def test_na_information_reaches_pipeline_result():
    result, _ = judge(verdict({"knowledge_fidelity": None, "clinical_safety": 3}), summary=NO_RULES)
    clinical, quality = result["score_summary"]["clinical"], result["score_summary"]["writing_quality"]
    assert (clinical["not_applicable_count"], clinical["not_applicable_ids"]) == (1, ["knowledge_fidelity"])
    assert (clinical["total_score"], clinical["max_score"], clinical["normalized_score"]) == (27, 28, 96.43)
    assert (quality["not_applicable_count"], quality["not_applicable_ids"]) == (0, [])


# ── 8. 프롬프트 일관성 ─────────────────────────────────────

def test_v4_prompt_title_and_criteria_list():
    system = load_judge_prompt(version=4).system
    assert system.splitlines()[0] == "# 로르샤흐 보고서 평가 Judge v4"
    assert "Judge v3" not in system
    assert re.findall(r"^\[평가 항목 \d+: (\w+)\]", system, re.M)[-4:] == list(QUALITY)
    listed = {line.strip() for line in system.splitlines()}
    assert set(ALL) <= listed
    assert "평가 항목은 총 12개" in system and "평가 항목이 정확히 12개인가?" in system


def test_v4_prompt_has_no_instruction_limiting_evaluation_to_eight():
    """8개라는 표현은 '기존 8개 + 신규 4개'처럼 임상 항목만 가리킬 때만 허용한다."""
    system = load_judge_prompt(version=4).system
    lines = [line for line in system.splitlines() if re.search(r"8\s*(?:개|가지)|여덟", line)]
    assert lines and all("기존" in line for line in lines)
    for old in ("다음 8개 평가 항목", "정확히 8개", "기존 8개 평가 항목과 JSON Schema를 유지한다"):
        assert old not in system


def test_v4_prompt_states_quality_deduction_policy():
    text = " ".join(load_judge_prompt(version=4).system.split())
    policy = text.split("[Judge v4 작성 품질 감점 검증]", 1)[1]
    for rule in ("4점 미만을 부여하는 경우 error 또는 omission 유형의 구체적인 판단 근거를 포함한다",
                 "limitation 유형만으로 감점하지 않는다", "error는 실제 보고서의 정확한 인용문을 포함한다",
                 "null을 허용한다", "improvements에 구체적인 개선 사항을 포함한다"):
        assert rule in policy


# ── 9. 결정론적 본문 수치 검증 ──────────────────────────────

EVIDENCE = build(SUPPORTED)["required_evidence"]
EB = {"core.EB.left": "3", "core.EB.right": "3.5"}
SMALL_EB = {"core.eb.left": 5, "core.eb.right": 3}
ADJ_D, EA = {"core.Adj D": "-1"}, {"core.EA": "6.5"}


def body_check(text, evidence):
    check = evaluate_judge_v4_body(text, evidence)
    assert check["passed"] is (check["error_code"] is None)
    return check


def assert_body_failed(text, evidence, message=""):
    check = body_check(text, evidence)
    assert check["passed"] is False and check["error_code"] == "OUTPUT_CHECK_FAILED", text
    assert message in check["message"] and check["validated_paths"] is None


@pytest.mark.parametrize("summary", [SUPPORTED, NO_RULES], ids=["supported", "no_rules"])
def test_body_with_all_exact_numbers_passes(summary):
    evidence = build(summary)["required_evidence"]
    assert body_check(body_of(evidence), evidence) == {
        "passed": True, "error_code": None, "validated_paths": sorted(evidence)}


@pytest.mark.parametrize("path", EVIDENCE)
def test_body_missing_one_required_number_fails(path):
    assert_body_failed(body_of(EVIDENCE, texts={path: None}), EVIDENCE, "누락")
    assert_body_failed(body_of(EVIDENCE, texts={path: f"{LABELS[path]}을 검토하였다."}), EVIDENCE, "누락")


@pytest.mark.parametrize("path", EVIDENCE)
def test_body_with_wrong_number_fails(path):
    assert_body_failed(body_of(EVIDENCE, texts={path: f"{LABELS[path]}은 99이다."}), EVIDENCE, "일치하지")
    assert_body_failed(body_of(EVIDENCE) + f" {LABELS[path]}은 99이다.", EVIDENCE, "일치하지")


@pytest.mark.parametrize("extra", ["CDI는 2이다.", "R은 22이다.", "DEPI는 3이다.", "D는 0이다.", "eb는 5:3이다."])
def test_body_with_number_outside_evidence_fails(extra):
    assert_body_failed(body_of(EVIDENCE) + " " + extra, EVIDENCE, "허용되지 않은")


@pytest.mark.parametrize("evidence,text,ok", [
    (EB, "EB는 3:3.5이다.", True), (EB, "EB = 3 : 3.5", True), (EB, "EB(3:3.5)", True),
    (EB, "EB의 M은 3이고 EB의 WSumC는 3.5이다.", True), (EB, "EB(M)는 3, EB(WSumC)는 3.5이다.", True),
    (SMALL_EB, "eb는 5:3이다.", True), (SMALL_EB, "eb 왼쪽은 5, eb 오른쪽은 3이다.", True),
    (SMALL_EB, "eb(FM+m)=5, eb(right)=3", True),
    (EB, "EB는 3.5:3이다.", False), (EB, "EB는 3:9이다.", False), (EB, "EB는 9:3.5이다.", False),
    (EB, "EB의 M은 3이다.", False), (EB, "EB의 WSumC는 3.5이다.", False), (EB, "eb는 3:3.5이다.", False),
    (SMALL_EB, "eb는 3:5이다.", False), (SMALL_EB, "eb 왼쪽은 5이다.", False), (SMALL_EB, "EB는 5:3이다.", False),
])
def test_eb_and_small_eb_components(evidence, text, ok):
    if ok:
        assert body_check(text, evidence)["validated_paths"] == sorted(evidence)
    else:
        assert_body_failed(text, evidence)


@pytest.mark.parametrize("evidence", [{}, None])
def test_empty_required_evidence_fails(evidence):
    assert body_check(body_of(EVIDENCE), evidence) == {
        "passed": False, "error_code": "NO_REQUIRED_EVIDENCE", "validated_paths": []}


def test_pipeline_with_empty_required_evidence_stops_before_call():
    """필수 근거가 없는 요약표는 프롬프트 구성 단계에서 막혀 만점 평가로 이어지지 않는다."""
    empty = make_summary(adj_d=None, cdi=None, lam=None, r=None, ea="N/A")
    assert build(empty)["required_evidence"] == {}
    client = StubClient(dumps(verdict()))
    with pytest.raises(ValueError, match="비어 있습니다"):
        run(client, summary=empty, content=body_of(EVIDENCE))
    assert client.calls == []


@pytest.mark.parametrize("version", ["v12", "v13", "v14", "v15"])
@pytest.mark.parametrize("content,passed", [
    (body_of(EVIDENCE), True), (body_of(EVIDENCE, texts={"core.Adj D": None}), False),
    (body_of(EVIDENCE, texts={"core.EA": "EA는 99이다."}), False), (body_of(EVIDENCE) + " CDI는 2이다.", False),
], ids=["exact", "missing", "wrong", "not_allowed"])
def test_v4_pipeline_applies_body_check_to_every_report_version(version, content, passed):
    result, client = judge(verdict(), version=version, judge_version=4, content=content)
    check = result["deterministic_evaluation"]["body_number_check"]
    assert check == evaluate_judge_v4_body(content, EVIDENCE) and check["passed"] is passed
    assert result["score_summary"]["clinical"]["normalized_score"] == 100.0
    assert result["score_summary"]["writing_quality"]["normalized_score"] == 100.0
    assert result["review_status"] == {
        "additional_review_required": not passed, "review_reasons": [] if passed else ["BODY_NUMBER_CHECK_FAILED"],
        "critical_issue_count": 0, "clinical_review_required": True}
    assert len(client.calls) == 1


def test_body_failure_is_added_to_other_review_reasons():
    result, _ = judge(verdict({"conciseness": 1}), content=CONTENT)
    assert result["review_status"]["review_reasons"] == ["LOW_WRITING_CRITERION_SCORE", "BODY_NUMBER_CHECK_FAILED"]


@pytest.mark.parametrize("version,judge_version", [("v11", 1), ("v11", 2), (None, None), ("v12", 3), ("v13", 3), ("v14", None)])
def test_v1_to_v3_do_not_run_body_check(version, judge_version):
    evidence = LEGACY_EVIDENCE if version in ("v11", None) else None
    result, _ = judge(verdict(ids=CLINICAL), version=version, judge_version=judge_version, evidence=evidence,
                      content=CONTENT + " EA는 99이다.")
    assert set(result["deterministic_evaluation"]) == {"required_evidence_check"}
    assert result["review_status"]["review_reasons"] == []


# ── 10. 본문 수치 검증 결함 재현 ────────────────────────────
# test_defect_*는 2026-12-23 운영 코드에서 실패한다. 운영 코드를 고치면 통과해야 하며 기대값을 바꾸거나 건너뛰지 않는다.

@pytest.mark.parametrize("text", [
    "Adj D가 -1이라면 의미가 있다.", "Adj D가 -1인 경우 의미가 있다.", "Adj D는 -1이 아니다.", "Adj D 기준값은 -1이다.",
    "Adj D는 -1 이하이다.", "Adj D는 -1점 이하이다.", "Adj D는 -1보다 낮다."])
def test_unobserved_mention_does_not_count_as_evidence(text):
    assert_body_failed(text, ADJ_D, "누락")


@pytest.mark.parametrize("text", [
    "Adj D가 -1이면 의미가 있다.", "Adj D가 -1일 때 의미가 있다.", "Adj D가 -1일 경우 의미가 있다.",
    "Adj D가 -1점이라면 의미가 있다.", "Adj D가 -1점인 경우 의미가 있다.", "Adj D가 -1이었다면 달랐다.",
    "Adj D가 -1이라고 가정하면 달라진다.", "Adj D가 -1이거나 낮으면 의미가 있다.",
    "Adj D는 -1점이 아니다.", "Adj D는 -1은 아니다.", "Adj D는 -1이라고 볼 수 없다.", "Adj D는 -1로 나타나지 않았다.",
    "Adj D는 -1을 기준으로 해석한다.", "Adj D는 -1을 넘는다.", "Adj D는 -1에 도달하지 않았다."])
def test_defect_unobserved_mention_counts_as_evidence(text):
    """조건·부정·기준값 문장만 있으면 실제 수치가 누락된 것이다."""
    assert_body_failed(text, ADJ_D)


@pytest.mark.parametrize("label,evidence,pair", [("EB", EB, "3:3.5"), ("eb", SMALL_EB, "5:3")], ids=["EB", "eb"])
@pytest.mark.parametrize("tail", ["라면 의미가 있다.", "이면 의미가 있다.", "인 경우 의미가 있다.", "가 아니다.", "이 아니다.",
                                  " 이상이다."])
def test_defect_unobserved_pair_counts_as_evidence(label, evidence, pair, tail):
    assert_body_failed(f"{label}가 {pair}{tail}", evidence)


@pytest.mark.parametrize("evidence,text", [
    (EB, "EB는 3:3.5이다. EB가 4:9라면 달랐다."), (EB, "EB는 3:3.5이다. EB는 4:9가 아니다."),
    (SMALL_EB, "eb는 5:3이다. eb가 4:9라면 달랐다."), (SMALL_EB, "eb는 5:3이다. eb는 4:9가 아니다."),
    (EA, "EA는 6.5이다. EA가 99이면 달랐다."), (EA, "EA는 6.5이다. EA가 99일 때 다르다."),
])
def test_defect_correct_body_is_rejected_for_hypothetical_number(evidence, text):
    """관찰값을 정확히 적었으므로 가정·부정한 다른 수치 때문에 실패하면 안 된다."""
    assert body_check(text, evidence)["passed"] is True, text


@pytest.mark.parametrize("evidence,text", [
    (EB, "EB는 3:3.5이다. EB 비율은 4:9이다."), (EB, "EB는 3:3.5이다. EB는 4 대 9이다."), (EB, "EB는 3:3.5:7이다."),
    (SMALL_EB, "eb는 5:3이다. eb 비율은 4:9이다."), (SMALL_EB, "eb는 5:3이다. eb는 4 대 9이다."), (SMALL_EB, "eb는 5:3:7이다."),
    (EA, "EA는 6.5이다. EA는 실제로 99이다."), (EA, "EA는 6.5이다. EA 총점은 99이다."),
])
def test_defect_contradicting_number_is_not_detected(evidence, text):
    assert_body_failed(text, evidence)


@pytest.mark.parametrize("extra", ["SumY는 9이다.", "m은 9이다.", "Afr는 0.9이다.", "Zd는 9이다."])
def test_defect_unlisted_indicator_is_not_detected(extra):
    """검사기의 지표 이름표에 없는 지표는 허용되지 않은 수치인데도 통과한다."""
    assert_body_failed("EA는 6.5이다. " + extra, EA)


@pytest.mark.parametrize("evidence,text", [
    ({"core.SumC'": 4}, "SumC\u2032=4"), (EB, "EB의 두 구성값이 각각 3과 3.5이다."),
    (SMALL_EB, "eb의 두 구성값=5와 3"),
], ids=["prime_mark", "EB_components", "eb_components"])
def test_defect_exact_number_in_real_report_wording_is_rejected(evidence, text):
    """실제 v12~v14 보고서에 나온 표기: 수치가 정확한데 누락으로 판정한다."""
    assert body_check(text, evidence)["passed"] is True, text
