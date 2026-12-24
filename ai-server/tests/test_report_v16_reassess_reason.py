"""보고서 v16·Judge v5의 재평가(reassess) 이유 전달 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

컨텍스트에 이유가 정확히 실리는지만 확인한다. 실제 LLM이 그 이유를 본문에 쓰는지는 이 파일로 검증되지 않는다.

test_defect_*는 2026-12-23 운영 코드의 결함을 재현한다. 운영 코드를 고치면 통과해야 하며 기대값을 바꾸거나 건너뛰지 않는다.
"""
import asyncio
import copy
import json
from pathlib import Path

import pytest

import app.report_interpretation_v2 as engine
from app.config import ROOT
from app.report import FakeReportClient, ReportError, generate_report_draft, report_settings
from app.report_interpretation_v2 import (
    build_control_report_context_v2 as build,
    prepare_report_context_v15 as prepare_v15,
    prepare_report_context_v16 as prepare_v16,
)
from app.report_judge_prompts import load_judge_prompt
from app.report_judge_runner import run_report_judge
from app.report_judge_schemas import CRITERION_IDS_V4
from app.report_prompts import PROMPT_VERSION, REPORT_PROMPT_VERSION, load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json, set_path  # noqa: F401

ALLOWED, CONTEXT = "[사용 가능한 근거 지표]", "[최종 단계별 해석 결과]"
ROWS = {r["index"]: r["summary"] for r in json.loads(
    (Path(__file__).parent / "data" / "backend_v12_summaries.json").read_text(encoding="utf-8"))}

# 운영 코드에서 가져오지 않고 직접 적은 기대 문장
NOT_MET = ("EA와 EB 및 Lambda의 관계가 초기 통제능력 가설의 신뢰성을 지지하는 조건을 충족하지 않았다. "
           "이는 초기 가설이 틀렸다는 판정이 아니다.")
UNCERTAIN = "EA와 EB 및 Lambda를 통한 신뢰성 평가가 확정되지 않아 초기 가설의 판단을 유보한다."
AGE = ("연령 정보가 없어 연령 의존적 재평가 규칙을 적용하지 않았다. "
       "해당 규칙의 임상 해석은 확정하거나 추정하지 않는다.")
ADJ_ES = ("Adj es는 Adj D의 과대평가 또는 과소평가 가능성을 검토하는 지표이나, "
          "연령별 기대 범위와 비교하지 않았으므로 방향을 단정하지 않는다.")
R_ROLE = "R은 통제능력 평가의 타당성을 검토하는 보조 지표이며, R만으로 Adj D의 신뢰성을 확정할 수 없다."
NO_RESTORE = "관련 지표의 관계와 판단 유보 이유를 설명하되 보류된 초기 가설을 임상 소견으로 복원하지 않는다."
REASONS = [NOT_MET, UNCERTAIN, AGE, ADJ_ES, R_ROLE, NO_RESTORE]

INTERPRETATION = {
    "CONTROL_003": "스트레스에 대한 내성과 행동을 조절하는 능력이 상대적으로 높을 가능성이 있다.",
    "CONTROL_014": "EA는 해석할 수 있으나 Adj D가 실제 통제능력을 부정확하게 반영할 가능성이 있다.",
    "CONTROL_023": "욕구를 경험하거나 처리하는 방식이 비전형적이거나 욕구가 긴급하게 작용할 가능성이 있다.",
}

C2 = ROWS[547]
C2_EVIDENCE = {"core.Adj D": "+1", "core.EA": "6", "core.EB.left": "3", "core.EB.right": "3", "core.L": 2.11,
               "core.R": 28, "core.Adj es": 2, "core.FM": 0}
CASE_013 = make_summary(left=2, right=1.5, adj_d="-3")
D2 = make_summary(left=0, right=6, lam=0.54, d="-1", r=20, es=10, adj_es=8, cdi=3)
D3 = make_summary(left=6, right=0, lam=0.75, d="0", r=21, es=6, adj_es=6, cdi=3)
CASES = {"D2": D2, "D3": D3, "013": CASE_013, **{f"row{i}": s for i, s in ROWS.items()}}
each_case = pytest.mark.parametrize("name", CASES)


def like_c2(**kw):
    """C2와 같은 분기(EB 양쪽 > 0, Lambda 1 이상, EA 4~6)에서 일부 값만 바꾼다."""
    return make_summary(**{**dict(left=3, right=3, lam=2.11, adj_d="+1", fm=0, r=28, adj_es=2, cdi=3), **kw})


def added(summary):
    """이유 전달로 새로 붙은 limitations. 기존 항목은 앞쪽에 그대로 있어야 한다."""
    base = prepare_v15(build(summary))["limitations"]
    now = prepare_v16(build(summary), summary)["limitations"]
    assert now[:len(base)] == base
    return now[len(base):]


def numbers(evidence, skip=None):
    return " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p != skip)


def generate(summary, version=16, client=None, body=None):
    evidence = build(summary)["required_evidence"]
    client = client or StubClient(dumps({
        "content": body or "내담자의 통제 양상을 기술한다. " + numbers(evidence),
        "evidenceScores": [{"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    response = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", version),
        report_settings(provider="fake", backoff=0)))
    return response, client


def judge(summary, version="v16", judge_version=None, criteria=12):
    context = build(summary)
    evidence = context["required_evidence"]
    rows = [{"criterion_id": c, "applicable": True, "score": 4, "reason": "사유",
             "findings": [{"finding_type": "strength", "report_excerpt": "본문이다", "knowledge_ids": [], "rule_ids": [],
                           "indicator_paths": [], "description": "설명"}]} for c in CRITERION_IDS_V4[:criteria]]
    if not any(context[k] for k in ("findings", "independent_findings", "active_hypothesis", "qualified_hypothesis")):
        rows[0].update(applicable=False, score=None, findings=[])
    client = StubClient(dumps({"criteria": rows, "critical_issues": [], "strengths": ["장점"], "improvements": []}),
                        model="gpt-6.1-terra", usage={"input": 100, "output": 50})
    result = asyncio.run(run_report_judge(
        client=client, summary=summary, report_content="본문이다. " + numbers(evidence), report_version=version,
        prompt=None if judge_version is None else load_judge_prompt(version=judge_version),
        evidence_scores=[{"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}],
        allowed_evidence={}, rule_results=[], context_results=[], evidence_policy={"entries": []}, required_result={}))
    return result, client


def judge_data(client):
    return json.loads(client.calls[0][1].split("[평가 데이터 JSON]\n", 1)[1])


# ── 1·2. 이유와 Adj es·R의 역할 전달 ─────────────────────────

def test_c2_receives_every_reason_once_and_in_order():
    assert added(C2) == [NOT_MET, AGE, ADJ_ES, R_ROLE, NO_RESTORE]


def test_c2_reasons_reach_report_prompt_and_judge_prompt():
    report_context = section_json(generate(C2)[1].calls[0][1], CONTEXT)
    judged = judge_data(judge(C2)[1])["required_result"]
    for context in (report_context, judged):
        assert [x for x in context["limitations"] if x in REASONS] == [NOT_MET, AGE, ADJ_ES, R_ROLE, NO_RESTORE]


@pytest.mark.parametrize("path,sentence", [("core.Adj es", ADJ_ES), ("core.R", R_ROLE)])
def test_indicator_role_is_explained_only_when_indicator_is_usable(path, sentence):
    for value in (None, "-", -1):
        summary = set_path(like_c2(), path, value)
        assert added(summary) == [x for x in (NOT_MET, AGE, ADJ_ES, R_ROLE, NO_RESTORE) if x != sentence]
        assert path not in prepare_v16(build(summary), summary)["required_evidence"]


# ── 3. 보류된 가설·CONTROL_014 해석이 복원되지 않음 ─────────────

@pytest.mark.parametrize("adj_d", ["+1", "0", "-1", "-3"])
def test_held_hypothesis_and_control_014_are_not_restored(adj_d):
    summary = like_c2(adj_d=adj_d)
    held = engine.interpret_control_v2(summary)["initial_hypothesis"]
    context = prepare_v16(build(summary), summary)
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None
    assert context["independent_findings"] == []
    assert [f["rule_id"] for f in context["findings"]] == ["CONTROL_023"]
    for text in (generate(summary)[1].calls[0][1], judge(summary)[1].calls[0][1]):
        for forbidden in (held["rule_id"], held["interpretation"], "CONTROL_012", "CONTROL_014",
                          INTERPRETATION["CONTROL_014"], "부정확하게 반영"):
            assert forbidden not in text


def test_c2_held_hypothesis_is_control_003():
    """위 시험이 빈 비교가 되지 않도록 C2의 보류 가설을 규칙표 기준으로 고정한다."""
    held = engine.interpret_control_v2(C2)["initial_hypothesis"]
    assert (held["rule_id"], held["interpretation"]) == ("CONTROL_003", INTERPRETATION["CONTROL_003"])
    rules = {r["rule_id"]: r for r in engine.load_control_knowledge_v2()["rules"]}
    assert rules["CONTROL_014"]["interpretation"] == INTERPRETATION["CONTROL_014"]


# ── 4. CONTROL_023·필수 근거 8개·자료형 ────────────────────────

def test_c2_finding_and_eight_evidence_values_are_kept():
    context = prepare_v16(build(C2), C2)
    [finding] = context["findings"]
    assert (finding["rule_id"], finding["interpretation"], finding["evidence"]) == (
        "CONTROL_023", INTERPRETATION["CONTROL_023"], {"core.FM": 0})
    assert finding["limitations"] == ["두 가지 가능성 중 어느 하나를 점수만으로 확정하지 않는다."]
    report_user = generate(C2)[1].calls[0][1]
    data = judge_data(judge(C2)[1])
    for evidence in (context["required_evidence"], section_json(report_user, ALLOWED),
                     section_json(report_user, CONTEXT)["required_evidence"],
                     data["allowed_evidence"], data["required_result"]["required_evidence"]):
        assert evidence == C2_EVIDENCE and len(evidence) == 8
        assert {k: type(v) for k, v in evidence.items()} == {k: type(v) for k, v in C2_EVIDENCE.items()}


def test_c2_generation_and_judge_checks_pass():
    response, _ = generate(C2)
    assert response.promptVersion == "v16"
    assert {s.name: s.value for x in response.evidenceScores for s in x.scores} == C2_EVIDENCE
    assert generate(C2, client=FakeReportClient(report_settings(provider="fake")))[0].promptVersion == "v16"
    result, _ = judge(C2)
    assert result["deterministic_evaluation"]["required_evidence_check"]["passed"] is True
    assert result["deterministic_evaluation"]["body_number_check"]["passed"] is True


@pytest.mark.parametrize("path", C2_EVIDENCE)
def test_c2_body_still_requires_each_of_the_eight_values(path):
    with pytest.raises(ReportError) as e:
        generate(C2, body="내담자의 통제 양상을 기술한다. " + numbers(C2_EVIDENCE, skip=path))
    assert e.value.code == "OUTPUT_CHECK_FAILED"


# ── 5. CONTROL_013 적용 여부 ───────────────────────────────

@pytest.mark.parametrize("adj_d", ["+1", "0", "-1", "-3"])
def test_control_013_keeps_its_own_explanation(adj_d):
    summary = make_summary(left=2, right=1.5, adj_d=adj_d)
    context = prepare_v16(build(summary), summary)
    assert context["hypothesis_status"] == "reassess" and context["qualified_hypothesis"] is not None
    assert "CONTROL_013" in [f["rule_id"] for f in context["findings"]]
    assert added(summary) == [] and context == prepare_v16(build(summary))


@pytest.mark.parametrize("left,right,lam,applies", [
    (2, 1.5, 0.98, True), (2, 1.5, 0.99, False), (1, 0.5, 0.5, True), (0, 3.5, 0.5, False), (3, 0, 0.5, False)])
def test_control_013_boundary_decides_which_explanation_is_used(left, right, lam, applies):
    summary = make_summary(left=left, right=right, lam=lam)
    context = prepare_v16(build(summary), summary)
    assert context["hypothesis_status"] == "reassess"
    assert ("CONTROL_013" in [f["rule_id"] for f in context["findings"]]) is applies
    assert (NOT_MET in context["limitations"]) is not applies
    assert (NO_RESTORE in context["limitations"]) is not applies


# ── 6. 누락·불일치·EB 0 ───────────────────────────────────

@pytest.mark.parametrize("lam", [0, 0.5, 0.98, 0.99, 1, 1.01, 2.11])
def test_reasons_match_rule_table_on_grid(lam):
    """규칙표 조건을 직접 옮긴 판정과 비교한다. 연령 문장은 CONTROL_014의 연령 외 조건을 충족할 때만 붙는다."""
    seen = set()
    for left in range(6):
        for right in (x / 2 for x in range(10)):
            ea, both = left + right, left > 0 and right > 0
            stop = (ea < 4 and lam >= 1) or (left == 0 and right > 3.5) or (right == 0 and left > 3)
            support = both and ((lam < 1 and ea > 3.5) or (lam > 0.99 and ea > 6))
            rule_013 = both and ea < 4 and lam < 0.99
            got = added(make_summary(left=left, right=right, lam=lam))
            explained = not (stop or support or rule_013)
            assert [x for x in got if x != AGE] == ([NOT_MET, ADJ_ES, R_ROLE, NO_RESTORE] if explained else [])
            assert (AGE in got) is (explained and both and lam >= 1)
            seen.add(explained)
    assert seen == {True, False}


@pytest.mark.parametrize("summary", [
    set_path(like_c2(), "core.L", None), set_path(like_c2(), "core.L", "-"), make_summary(ea="9")],
    ids=["lambda_null", "lambda_dash", "ea_eb_mismatch"])
def test_unresolved_support_is_reported_as_uncertain_not_as_unmet(summary):
    got = added(summary)
    assert UNCERTAIN in got and NOT_MET not in got


@pytest.mark.parametrize("path", ["core.EB.left", "core.EB.right"])
def test_missing_eb_with_ea_and_lambda_outside_support_range_is_definitely_unmet(path):
    """EA 6·Lambda 2.11이면 EB 값과 무관하게 지지 조건이 거짓이다."""
    got = added(set_path(like_c2(), path, None))
    assert NOT_MET in got and UNCERTAIN not in got


@pytest.mark.parametrize("summary", [
    set_path(like_c2(), "core.EA", None), like_c2(ea="9"), set_path(like_c2(), "core.Adj D", None),
    set_path(like_c2(adj_d="0"), "specialIndices.CDI.score", None), set_path(make_summary(), "core.Adj D", None),
    make_summary(left=0, right=3, lam="-")],
    ids=["ea_null", "mismatch_high_lambda", "adj_d_null", "cdi_null", "ea_only_support", "eb_zero_lambda_dash"])
def test_undetermined_status_gets_no_reassessment_reason(summary):
    assert build(summary)["hypothesis_status"] == "undetermined"
    assert added(summary) == []


def test_ea_eb_mismatch_keeps_unusable_ea_out_of_context():
    summary = make_summary(ea="9")
    context = section_json(generate(summary)[1].calls[0][1], CONTEXT)
    assert context["hypothesis_status"] == "reassess" and "core.EA" not in context["required_evidence"]
    assert any("합이 일치하지 않는다" in x for x in context["limitations"])


@pytest.mark.parametrize("summary", [
    ROWS[3], ROWS[6], ROWS[22], ROWS[38], make_summary(left=0, right=3), make_summary(left=3, right=0),
    make_summary(left=2, right=1.5, lam=0.99), make_summary(ea="9")],
    ids=["row3", "row6", "row22", "row38", "eb_left_zero", "eb_right_zero", "lambda_0.99", "mismatch_low_lambda"])
def test_defect_age_reason_is_added_when_control_014_cannot_apply_at_any_age(summary):
    """CONTROL_014는 EB 양쪽 > 0이고 Lambda 1 이상일 때만 성립한다. 이 사례들은 연령을 알아도 적용되지 않으므로
    "연령 정보가 없어 적용하지 않았다"는 실제 이유가 아니다."""
    core = summary["core"]
    assert float(core["EB"]["left"]) == 0 or float(core["EB"]["right"]) == 0 or float(core["L"]) < 1
    got = added(summary)
    assert NO_RESTORE in got                                       # 이유 전달 분기를 실제로 지난다
    assert AGE not in got


# ── 6-1. CONTROL_014 연령 외 조건의 경계 ───────────────────────

def test_control_014_definition_splits_into_age_and_non_age_conditions():
    """운영 코드는 최상위 or 묶음만 연령 조건으로 보고 뺀다. 지식 JSON의 구조가 그 가정과 맞는지 고정한다."""
    [rule] = [r for r in engine.load_control_knowledge_v2()["rules"] if r["rule_id"] == "CONTROL_014"]
    assert rule["requires_age"] is True and rule["automatic_application"] is False
    assert rule["conditions"]["operator"] == "and"
    age = [c for c in rule["conditions"]["items"] if c["operator"] == "or"]
    rest = [c for c in rule["conditions"]["items"] if c["operator"] != "or"]
    assert len(age) == 1 and all("normative.age_group" in dumps(branch) for branch in age[0]["items"])
    assert rest == [
        {"operator": "and", "items": [{"path": "core.EB.left", "operator": "gt", "value": 0},
                                      {"path": "core.EB.right", "operator": "gt", "value": 0}]},
        {"path": "core.L", "operator": "ge", "value": 1.0}]


@pytest.mark.parametrize("left,right,lam,expected", [
    (3, 3, 1, True), (3, 3, 1.0, True), (3, 3, "1.0", True), (3, 3, "1.00", True), (3, 3, 1.01, True),
    (5, 0.5, 1, True), (1, 3, 1, True), (3, 1, 1, True), (3, 3, 2.11, True)])
def test_age_reason_is_added_from_the_exact_boundary(left, right, lam, expected):
    assert (AGE in added(like_c2(left=left, right=right, lam=lam))) is expected


@pytest.mark.parametrize("left,right,lam", [
    (2, 1.5, 0.99), (2, 1.5, "0.99"), (2, 1.5, 0.999), (0, 3.5, 0.5), (3, 0, 0.5), (0, 0, 0.5), (0, 3, 0)])
def test_age_reason_is_not_added_below_the_boundary(left, right, lam):
    got = added(make_summary(left=left, right=right, lam=lam))
    assert NO_RESTORE in got and AGE not in got


@pytest.mark.parametrize("path", ["core.EB.left", "core.EB.right", "core.L"])
@pytest.mark.parametrize("value", [None, "", "-", "N/A", -1, True, "NaN"], ids=repr)
def test_age_reason_is_not_added_when_a_precondition_is_unusable(path, value):
    """선행 조건을 판정할 수 없으면(결측·잘못된 값) 연령만이 이유라고 말할 수 없다."""
    got = added(set_path(like_c2(), path, value))
    assert NO_RESTORE in got and AGE not in got


@pytest.mark.parametrize("missing", ["core.EB.left", "core.EB.right", "core.L"])
def test_age_reason_is_not_added_when_the_key_is_absent(missing):
    summary = copy.deepcopy(like_c2())
    *parents, last = missing.split(".")
    node = summary
    for key in parents:
        node = node[key]
    del node[last]
    got = added(summary)
    assert NO_RESTORE in got and AGE not in got


@pytest.mark.parametrize("normative", [
    {"age_group": "adult"}, {"age_group": "child", "EA_status": "below_average"},
    {"age_group": "child", "EA_status": "average"}], ids=["adult", "child_below", "child_average"])
def test_age_norms_are_never_applied_automatically(normative):
    """요약표에 연령 규준 값이 섞여 들어와도 CONTROL_014를 적용하지 않고 결과가 달라지지 않는다."""
    summary = {**like_c2(), "normative": normative}
    [rule] = [e for e in engine.interpret_control_v2(summary)["evaluations"] if e["rule_id"] == "CONTROL_014"]
    assert (rule["matched"], rule["status"], rule["reason"]) == (None, "skipped", "age_dependent_rule")
    context = prepare_v16(build(summary), summary)
    assert context == prepare_v16(build(like_c2()), like_c2())
    assert "CONTROL_014" not in dumps(context) and INTERPRETATION["CONTROL_014"] not in dumps(context)


# ── 7. 보고서와 Judge의 컨텍스트 일치 ──────────────────────────

@each_case
def test_report_v16_and_judge_v5_receive_the_same_context(name):
    summary = CASES[name]
    user = generate(summary)[1].calls[0][1]
    data = judge_data(judge(summary)[1])
    expected = {k: v for k, v in prepare_v16(build(summary), summary).items()
                if k not in {"observed_evidence", "consistency_issues"}}
    assert data["required_result"] == section_json(user, CONTEXT) == expected
    assert data["allowed_evidence"] == section_json(user, ALLOWED)


# ── 8. 엔진 판정·근거 불변 ────────────────────────────────────

@each_case
def test_only_limitations_change_and_inputs_are_not_mutated(name):
    summary = copy.deepcopy(CASES[name])
    original = build(summary)
    snapshot = copy.deepcopy(original)
    with_reason, without = prepare_v16(original, summary), prepare_v16(original)
    assert {k: v for k, v in with_reason.items() if k != "limitations"} == {
        k: v for k, v in without.items() if k != "limitations"}
    if original["hypothesis_status"] != "reassess" or original["qualified_hypothesis"]:
        assert with_reason == without
    assert prepare_v16(original, summary) == with_reason           # 반복 호출해도 누적되지 않는다
    assert original == snapshot and summary == CASES[name]


@pytest.mark.parametrize("summary,status,findings,independent,evidence", [
    (ROWS[1], "supported", ["CONTROL_012", "CONTROL_022"], [],
     {"core.Adj D": "0", "specialIndices.CDI.score": 3, "core.EA": "8", "core.EB.left": "6", "core.EB.right": "2",
      "core.L": 0.65, "core.FM": 7}),
    (C2, "reassess", ["CONTROL_023"], [], C2_EVIDENCE),
    (ROWS[37], "discarded", ["CONTROL_016"], [], {"core.EB.left": "0", "core.EB.right": "5"}),
    (ROWS[2], "abandoned", ["CONTROL_015"], [], {"core.EA": "1.5", "core.L": 2.2}),
    (ROWS[0], "undetermined", [], ["CONTROL_023"], {"core.FM": 0}),
    (ROWS[5], "discarded", ["CONTROL_017"], [], {"core.EB.left": "4", "core.EB.right": "0"}),
    (D2, "discarded", ["CONTROL_016"], [],
     {"core.EB.left": "0", "core.EB.right": "6", "core.L": 0.54, "core.EA": "6", "core.D": "-1"}),
    (D3, "discarded", ["CONTROL_017"], [],
     {"core.EB.left": "6", "core.EB.right": "0", "core.L": 0.75, "core.EA": "6", "core.D": "0"}),
], ids=["C1", "C2", "C3", "C4", "C5", "D1", "D2", "D3"])
def test_c1_to_c5_and_d1_to_d3_decisions(summary, status, findings, independent, evidence):
    context = prepare_v16(build(summary), summary)
    assert context["hypothesis_status"] == status
    assert [f["rule_id"] for f in context["findings"]] == findings
    assert [f["rule_id"] for f in context["independent_findings"]] == independent
    assert context["required_evidence"] == evidence
    assert {k: type(v) for k, v in context["required_evidence"].items()} == {k: type(v) for k, v in evidence.items()}
    assert bool(added(summary)) is (summary is C2)


# ── 10. 이전 버전 ─────────────────────────────────────────

def test_default_version_is_v16():
    assert (REPORT_PROMPT_VERSION, PROMPT_VERSION) == (16, "v16")
    assert load_report_prompt(ROOT / "prompts").version == 16


@pytest.mark.parametrize("version", [12, 13, 14, 15])
def test_older_reports_do_not_receive_reasons(version):
    context = section_json(generate(C2, version=version)[1].calls[0][1], CONTEXT)
    assert context["limitations"] == ["No applicable step 3 rule established reliability."]


@pytest.mark.parametrize("version,judge_version,criteria", [("v14", 3, 8), ("v14", 4, 12), ("v15", 4, 12)])
def test_older_judges_do_not_receive_reasons(version, judge_version, criteria):
    context = judge_data(judge(C2, version, judge_version, criteria)[1])["required_result"]
    assert context["limitations"] == ["No applicable step 3 rule established reliability."]


# ── 11. 엔진 추가 실행 ─────────────────────────────────────

@pytest.fixture
def engine_calls(monkeypatch):
    calls, original = [], engine.interpret_control_v2
    monkeypatch.setattr(engine, "interpret_control_v2", lambda s: calls.append(1) or original(s))
    return calls


@pytest.mark.parametrize("summary,version,expected", [
    (C2, 16, 2), (CASE_013, 16, 1), (ROWS[1], 16, 1), (ROWS[37], 16, 1), (C2, 15, 1), (C2, 14, 1)],
    ids=["C2", "013", "C1", "C3", "C2_v15", "C2_v14"])
def test_engine_runs_again_only_when_a_reason_is_needed(engine_calls, summary, version, expected):
    evidence = build(summary)["required_evidence"]
    client = StubClient(dumps({"content": "내담자의 통제 양상을 기술한다. " + numbers(evidence), "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    engine_calls.clear()
    asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", version),
        report_settings(provider="fake", backoff=0)))
    assert len(engine_calls) == expected


@pytest.fixture
def second_run_fails(monkeypatch):
    """첫 해석은 성공하고 이유 전달용 재실행만 실패하는 상황(지식 파일을 다시 읽다가 실패하는 경우 등)."""
    context = build(C2)
    monkeypatch.setattr(engine, "build_control_report_context_v2", lambda s: copy.deepcopy(context))

    def fail(_):
        raise OSError("지식 파일 읽기 실패")
    monkeypatch.setattr(engine, "interpret_control_v2", fail)


def test_report_wraps_failure_of_the_extra_run_without_calling_llm(second_run_fails):
    client = StubClient("{}")
    with pytest.raises(ReportError) as e:
        asyncio.run(generate_report_draft(
            ReportDraftRequest(examId=1, summary=C2), client, load_report_prompt(ROOT / "prompts", 16),
            report_settings(provider="fake", backoff=0)))
    assert e.value.code == "RAG_PREPARATION_FAILED" and client.calls == []


def test_judge_does_not_call_llm_when_the_extra_run_fails(second_run_fails):
    client = StubClient("{}")
    with pytest.raises(OSError):                                   # 기존 첫 해석 실패와 같이 감싸지 않고 전파한다
        asyncio.run(run_report_judge(
            client=client, summary=C2, report_content="본문이다.", report_version="v16", evidence_scores=[],
            allowed_evidence={}, rule_results=[], context_results=[], evidence_policy={}, required_result={}))
    assert client.calls == []
