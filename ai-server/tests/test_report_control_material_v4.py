"""해석 자료 4차(control_material="refined4") 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

기대값은 『로르샤하 해석 입문』의 숫자를 직접 옮겨 적었고 운영 코드나 지식 파일에서 가져오지 않는다.
실제 LLM이 이 자료로 어떤 글을 쓰는지는 이 파일로 검증되지 않는다.
"""
import asyncio
import copy
import itertools

import pytest

from app.config import ROOT
from app.report import ReportError, generate_report_draft, report_settings
from app.report_control_material_v4 import load_control_material_v4, refine_control_context_v4, writing_view
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests import test_report_control_material_v2 as old
from tests.test_report_control_material_v3 import v3
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json, set_path  # noqa: F401

AVOID = "단순하게 만들려는 경향이 뚜렷한 것으로 보인다"
LOW_ES, HIGH_ES = "내적 요구가 기대되는 수준보다 적은지", "내적 요구가 보통보다 많은지"
NOT_HIGH = "감당해야 하는 내적 요구가 보통보다 많은 상태로 보이지는 않는다."
ENOUGH, MORE = "심리적 자원이 충분한지", "심리적 자원이 보통보다 많은지"
LEVEL = "내담자의 전반적인 통제능력이 어느 수준인지는 판단하기 어렵다."
RECENT = "최근에는 상황과 관련된"
LOW_DEMAND = "내적 요구가 적"
ASD = dict(left=5, right=.5, lam=1.67, r=24, adj_d="0", d="0", cdi=2, eb_left=5, eb_right=1, es=6, adj_es=3, fm=1, sum_t=0)


def v4(summary):
    return refine_control_context_v4(old.base(summary), summary)


def text(context):
    items = old.holders(context)[1:]
    return "\n".join([t for h in items for t in [h["interpretation"], *h["limitations"]]]
                     + [x["text"] for x in context["limitations"]])


def ids(context):
    return [f["rule_id"] for f in (*context["findings"], *context["independent_findings"])]


def generate(summary, body="내담자의 특성을 기술한다.", drop=None, extra=None):
    evidence = {**v4(summary)["required_evidence"], **(extra or {})}
    values = " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p != drop)
    client = StubClient(dumps({"content": body + " " + values, "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    response = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", 16),
        report_settings(provider="fake", backoff=0), control_material="refined4"))
    return response, client


# ── 회피적 반응유형 (52~53쪽) ─────────────────────────────

@pytest.mark.parametrize("lam", [.5, .99, 1.0, 1.2, 1.31, 3])
@pytest.mark.parametrize("r", [13, 14, 16, 17, 30])
def test_avoidant_style_boundaries(lam, r):
    for half, adj_d in itertools.product(range(2, 28), ("-2", "0", "+1")):
        ea = half / 2
        context = v4(make_summary(left=1, right=ea - 1, lam=lam, r=r, adj_d=adj_d)) if ea > 1 else None
        if context is None:
            continue
        expected = lam >= 1 and ea >= 4 and r >= 14 and not (ea == 4 and r < 17)
        assert (AVOID in text(context)) is expected, (ea, adj_d)
        assert ids(context).count("CONTROL_029") == int(expected)
        if expected:                                 # 반응 수와 EB는 판단에만 쓴다
            assert {"core.L", "core.EA"} <= set(context["required_evidence"])
            assert "core.R" in context["internal_evidence"] and "core.R" not in context["required_evidence"]


@pytest.mark.parametrize("left,right", [(0, 5), (0, 3), (5, 0), (2, 0), (0, 0)])
def test_no_avoidant_style_when_one_side_is_zero(left, right):
    assert AVOID not in text(v4(make_summary(left=left, right=right, lam=2.0, r=25)))


@pytest.mark.parametrize("path,value", [("core.R", None), ("core.L", None), ("core.L", "-"), ("core.EA", None),
                                        ("core.EB.left", None), ("core.EA", "9")])
def test_no_avoidant_style_without_usable_values(path, value):
    """마지막 값은 EA가 EB의 합과 다른 경우다."""
    assert AVOID not in text(v4(set_path(make_summary(**ASD), path, value)))


@pytest.mark.parametrize("adj_d", ["-3", "-1", "0", "+1"])
def test_avoidant_style_does_not_depend_on_adj_d(adj_d):
    for right in (.5, 3):                            # Adj D를 믿기 어려운 EA 5.5와 믿을 수 있는 EA 8
        assert AVOID in text(v4(make_summary(**{**ASD, "adj_d": adj_d, "right": right})))
    assert AVOID in text(v4(set_path(make_summary(**ASD), "core.Adj D", None)))


def test_needs_wording_follows_the_avoidant_style_only():
    assert "성급하게 해소하려는" in text(v4(make_summary(**ASD)))
    other = text(v4(make_summary(fm=1)))
    assert "성급하게 작동하는" in other and "해소" not in other


# ── 연령에 따른 제한 (50~52, 57쪽) ────────────────────────────

@pytest.mark.parametrize("adj_es", range(0, 14))
def test_adj_es_direction(adj_es):
    context = v4(make_summary(**{**ASD, "adj_es": adj_es}))
    body = text(context)
    assert (NOT_HIGH in body) is (adj_es < 5)
    assert (LOW_ES in body) is (adj_es < 5)
    assert (HIGH_ES in body) is (5 <= adj_es <= 9)
    assert ("내적 요구는 보통보다 많다." in body) is (adj_es >= 10)
    assert context["required_evidence"]["core.Adj es"] == adj_es


@pytest.mark.parametrize("adj_d,adj_es,asked", [("0", 4, True), ("0", 5, False), ("-1", 4, False), ("0", 9, False)])
def test_low_demand_question_only_where_it_can_change_a_supported_result(adj_d, adj_es, asked):
    assert (LOW_ES in text(v4(make_summary(left=4, right=4, adj_d=adj_d, adj_es=adj_es)))) is asked


@pytest.mark.parametrize("lam", [.5, 1.5])
@pytest.mark.parametrize("adj_d", ["-1", "0", "+1"])
def test_resource_limit_only_where_ages_disagree(lam, adj_d):
    d = int(adj_d)
    for half in range(8, 28):
        ea = half / 2
        body = text(v4(make_summary(left=2, right=ea - 2, lam=lam, adj_d=adj_d, r=25)))
        unreliable_adj_d = lam >= 1 and ea <= 6
        assert (ENOUGH in body) is (ea < 7 and (unreliable_adj_d or d >= 0)), ea
        assert (MORE in body) is (9 < ea <= 11 and d > 0), ea
        assert (LEVEL in body) is unreliable_adj_d, ea
        assert (LOW_DEMAND in body) is (d > 0 and ea <= 9), ea
        assert body.count("연령") <= 2, ea           # 여러 물음도 한 문장으로 묶는다


@pytest.mark.parametrize("path", ["core.L", "core.EB.left", "core.EA"])
def test_no_resource_limit_when_reliability_is_unknown(path):
    assert "심리적 자원이" not in text(v4(set_path(make_summary(**ASD), path, None)))


def test_engine_wording_never_reaches_the_report_when_a_value_is_missing():
    for kwargs in ({}, ASD, dict(left=0, right=4), dict(left=2, right=1)):
        for path in ("core.L", "core.EA", "core.EB.left", "core.R", "core.D", "core.es", "core.Adj es", "core.FM"):
            body = text(v4(set_path(make_summary(**kwargs), path, None)))
            assert not [x for x in ("No applicable", "중단 조건", "신뢰성") if x in body], (kwargs, path)


def test_missing_adj_d_does_not_turn_reliability_into_a_finding():
    for summary in (make_summary(), make_summary(**ASD)):
        body = text(v4(set_path(summary, "core.Adj D", None)))
        assert not [x for x in ("신뢰성", "신뢰할 수 있는", "No applicable") if x in body]
        assert "Adj D 값을 확인할 수 없어" in body


def test_no_resource_level_when_ea_is_not_trustworthy():
    body = text(v4(make_summary(left=0, right=3, adj_d="0")))        # 52쪽: 한쪽이 0이면 EA를 의심한다
    assert ENOUGH not in body and MORE not in body and LEVEL in body


def test_reliable_ea_is_never_described_as_sufficient():
    context = v4(make_summary(**ASD))
    assert old.NO_LEVEL in old.writer(context)
    assert "자원이 풍부" not in text(context) and "자원이 제한" not in text(context)


# ── 12월 26일 감사의 빠진 내용 ─────────────────────────────

@pytest.mark.parametrize("d,adj_d,es,adj_es,shown", [
    ("-1", "0", 12, 10, True), ("-1", "0", 11, 10, False), ("0", "0", 12, 8, False), ("0", "+1", 9, 5, True)])
def test_situational_stress_condition(d, adj_d, es, adj_es, shown):
    """72쪽 D<Adj D, 77쪽 결과 1의 2점 이상. 1점 차이는 전문가 확인 전이라 쓰지 않는다."""
    assert (RECENT in text(v4(make_summary(left=6, right=6, d=d, adj_d=adj_d, es=es, adj_es=adj_es)))) is shown


@pytest.mark.parametrize("d,adj_d,marked,mild_risk,high_risk", [
    ("0", "+1", False, False, False), ("0", "+2", False, False, False), ("-1", "0", False, True, False),
    ("-1", "+1", True, True, False), ("-2", "-1", False, False, True), ("-4", "-2", True, False, False)])
def test_situational_stress_strength(d, adj_d, marked, mild_risk, high_risk):
    body = text(v4(make_summary(left=6, right=6, d=d, adj_d=adj_d, es=16, adj_es=12)))
    assert ("상당한 스트레스" in body, "충동적으로 생각하거나" in body, "문제가 생길 가능성이 매우 높다" in body) == (
        marked, mild_risk, high_risk)


def test_no_situational_stress_when_adj_d_is_unreliable():
    for kwargs in (dict(left=2, right=1.5, lam=.57), dict(left=5, right=.5, lam=1.67)):
        assert RECENT not in text(v4(make_summary(d="-4", adj_d="-2", es=16, adj_es=12, **kwargs)))


def test_flooding_and_constriction_keep_the_textbook_meaning():
    flooded, held = text(v4(make_summary(left=0, right=4))), text(v4(make_summary(left=4, right=0)))
    assert all(x in flooded for x in ("감정에 압도되어", "주의를 집중하기 어렵고", "충동적으로 생각하거나 행동할"))
    assert all(x in held for x in ("상당한 에너지", "위험이 상당히 높다")) and "무너" not in held


# ── 역할 구분과 기존 내용의 보존 ──────────────────────────────

GRID = [make_summary(left=l, right=r, lam=lam, adj_d=a, d=a, adj_es=e, fm=fm, sum_c=c, sum_v=v, sum_t=t, eb_left=x)
        for (l, r), lam, a, e, (fm, c, v, t, x) in itertools.product(
            [(2, 1), (2, 1.5), (3, 2), (4, 4), (6, 4), (7, 6), (0, 3), (0, 5), (5, 0)], [.5, .99, 1.5],
            ["-2", "-1", "0", "+1"], [3, 7, 12], [(3, 1, 0, 1, 5), (1, 3, 1, 2, 1), (6, 0, 0, 0, 7)])]


PARTS = 4


@pytest.mark.parametrize("part", range(PARTS))
def test_findings_and_values_of_refined3_are_kept(part):
    for summary in (old.CASES + GRID)[part::PARTS]:
        original = copy.deepcopy(summary)
        before, after = v3(summary), v4(summary)
        assert summary == original and before["hypothesis_status"] == after["hypothesis_status"]
        # 신뢰성 판정(012)은 내담자에 관한 소견이 아니어서 제한 문장으로 바뀐다
        assert set(ids(before)) - {"CONTROL_012"} <= set(ids(after)) and set(ids(after)) - set(ids(before)) <= {"CONTROL_029", "CONTROL_030"}
        for key in ("active_hypothesis", "qualified_hypothesis"):
            assert bool(before[key]) == bool(after[key])
        finding = before["recent_control"] and "확정하지" not in before["recent_control"]["interpretation"]
        assert bool(finding) == bool(after["recent_control"])          # D가 0 이상이면 소견이 아니라 작성자용 규칙이다
        body, internal = after["required_evidence"], after["internal_evidence"]
        assert not set(body) & set(internal)
        assert before["required_evidence"].items() <= {**internal, **body}.items()      # 사라진 근거가 없다
        assert bool(body) == bool(before["required_evidence"])
        linked = [h["evidence"] for h in old.holders(after)[1:]] + [x["evidence"] for x in after["limitations"]]
        assert all(e.items() <= body.items() for e in linked)
        moved = "실제보다" if LOW_DEMAND in text(after) else "EA, EB, Lambda는"
        old_rules = [x for x in old.writer(before) if moved not in x and not x.startswith("EA, EB, Lambda는")]
        assert set(old_rules) <= set(old.writer(after))


@pytest.mark.parametrize("part", range(PARTS))
def test_no_instruction_or_pending_content_in_report_text(part):
    for summary in (old.CASES + GRID)[part::PARTS]:
        context = v4(summary)
        body = text(context)
        pending = [x for x in old.PENDING if x != "회피" or "CONTROL_029" not in ids(context)]
        assert not [x for x in (*pending, "EB, Lambda의 관계", "조건을 충족") if x in body], body
        assert not [x for x in old.INSTRUCTION if x in body], body


def test_model_sees_only_the_writing_material():
    summary = make_summary(**ASD)
    response, client = generate(summary)
    system, user, _ = client.calls[0]
    context = v4(summary)
    assert system == load_report_prompt(ROOT / "prompts", 16).text
    assert section_json(user, "[최종 단계별 해석 결과]") == writing_view(context)
    assert section_json(user, "[사용 가능한 근거 지표]") == context["required_evidence"]
    assert load_control_material_v4()["writing_request"] in user
    assert not [x for x in ("core.EB", "core.R", "CONTROL_", "internal", "null") if x in user]
    assert response.promptVersion == "v16-cm4"
    scores = {s.name: s.value for g in response.evidenceScores for s in g.scores}
    assert scores == {**context["required_evidence"], **context["internal_evidence"]}
    assert [s.name for s in response.evidenceScores[-1].scores] == list(context["internal_evidence"])


@pytest.mark.parametrize("kwargs", [
    {"drop": "core.L"}, {"body": "반응 수(R=24)는 충분하다."}, {"body": "Adj es=4이다."},
    {"extra": {"core.R": 24}}, {"body": "writer_only에 따른다."}])
def test_output_checks_still_reject(kwargs):
    with pytest.raises(ReportError):
        generate(make_summary(**ASD), **kwargs)


@pytest.mark.parametrize("part", range(PARTS))
def test_natural_report_passes_the_output_checks(part):
    for summary in (old.CASES[::4] + GRID[::7])[part::PARTS]:
        context = v4(summary)
        if context["required_evidence"]:
            generate(summary, body=text(context).replace("\n", " "))


def test_every_entry_has_a_page():
    m = load_control_material_v4()
    groups = [m[k] for k in ("avoidant_style", "needs_with_avoidant_style", "situational_stress", "control_level_limit",
                             "low_demand_limit", "adj_es", "resource_level")] + list(m["replaced_interpretations"].values())
    assert all(g["printed_pages"] and all(48 <= p <= 87 for p in g["printed_pages"]) for g in groups)
