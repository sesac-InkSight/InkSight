"""해석 자료 개선 후보(control_material="refined") 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

기대값은 『로르샤하 해석 입문』의 숫자를 직접 옮겨 적었고 운영 코드나 지식 파일에서 가져오지 않는다.
실제 LLM이 이 자료로 어떤 글을 쓰는지는 이 파일로 검증되지 않는다.
"""
import asyncio
import copy
import json
from pathlib import Path

import pytest

from app.config import ROOT
from app.report import ReportError, generate_report_draft, report_settings
from app.report_control_material import age_independent_position, load_control_material, refine_control_context
from app.report_interpretation_v2 import (
    build_control_report_context_v2 as build, load_control_knowledge_v2, prepare_report_context_v16 as prepare_v16)
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json, set_path  # noqa: F401

ROWS = {r["index"]: r["summary"] for r in json.loads(
    (Path(__file__).parent / "data" / "backend_v12_summaries.json").read_text(encoding="utf-8"))}
REFERENCE = load_control_knowledge_v2()["normative_reference"]

RESOURCE = "활용 가능한 심리적 자원이 제한되어 있을 가능성이 있다."
DEMAND = "감당해야 할 내적 자극 요구가 보통 기대되는 수준보다 많으며"
STRUCTURED = "매우 구조화되고 일상적인 환경에서는 어느 정도 통제감을 유지하며 기능할 수 있다."
STRUCTURED_1 = "구조화되어 있고 요구가 분명한 상황에서는 이러한 어려움이 거의 나타나지 않을 수 있다."
UNRELIABLE = "EA가 4.0 미만이면 Adj D를 신뢰하기 어려우므로"
AGE_ADJ_ES = "연령 정보가 없어 Adj es가 기대 범위를 벗어났는지 판단하지 않는다."
LOW_EA = dict(left=2, right=1.5, lam=0.57)
# 전문가 답을 기다리는 내용과 교재에 없는 내용. 자료 어디에도 나오면 안 된다.
FORBIDDEN = ("과소평가되", "과소추정", "매우 높다", "상황적 스트레스", "자원이 풍부", "진단된", "충동적", "core.D\"")


def base(summary):
    return prepare_v16(build(summary), summary)


def refined(summary):
    return refine_control_context(base(summary), summary)


def ids(context):
    return [f["rule_id"] for f in context["findings"]]


def has(context, text):
    return text in dumps(context)


def generate(summary, material="refined", drop=None, extra=None):
    evidence = {**(refined if material == "refined" else base)(summary)["required_evidence"], **(extra or {})}
    body = " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p != drop)
    client = StubClient(dumps({"content": "내담자의 통제 양상을 기술한다. " + body, "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    response = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", 16),
        report_settings(provider="fake", backoff=0), control_material=material))
    return response, client


# ── 연령별 경계 ────────────────────────────────────────

AGES = {"adult": (7, 11), "10_12": (6, 10), "under_10": (4, 9)}       # 50쪽


@pytest.mark.parametrize("half", range(0, 31))
def test_ea_position_agrees_with_every_age_band(half):
    ea = half / 2
    sides = {"below" if ea < lo else "above" if ea > hi else "within" for lo, hi in AGES.values()}
    expected = sides.pop() if len(sides) == 1 else None
    assert age_independent_position("EA", str(ea), REFERENCE) == (None if expected == "within" else expected)


@pytest.mark.parametrize("value,expected", [(0, None), (4, None), (5, None), (8, None), (9, None), (10, "above"),
                                            (12, "above"), (None, None), ("-", None), (True, None)])
def test_adj_es_is_only_ever_high_without_age(value, expected):
    """57쪽: 보통 5~9, 12세 이하는 "약간 낮다". 하한은 알 수 없으므로 낮다는 판단은 하지 않는다."""
    assert age_independent_position("Adj es", value, REFERENCE) == expected


@pytest.mark.parametrize("adj_es,high", [(4, False), (8, False), (9, False), (10, True), (12, True)])
def test_age_limit_stays_only_when_age_would_change_the_answer(adj_es, high):
    context = refined(make_summary(**LOW_EA, adj_d="-2", adj_es=adj_es))
    assert (has(context, DEMAND), has(context, AGE_ADJ_ES)) == (high, not high)
    assert has(context, RESOURCE)                                      # EA<4는 어느 연령에서도 범위 아래다
    assert "연령 정보" not in dumps(context) or not high


# ── 자원량과 신뢰성, 전체 격자 ──────────────────────────────

@pytest.mark.parametrize("lam", [0.3, 0.98, 0.99, 1.0, 1.5])
@pytest.mark.parametrize("adj_es", [4, 9, 10])
def test_grid_matches_textbook_conditions(lam, adj_es):
    seen = set()
    for left in range(6):
        for right in (x / 2 for x in range(12)):
            summary = make_summary(left=left, right=right, lam=lam, adj_es=adj_es, adj_d="-2")
            ea, both = left + right, left > 0 and right > 0
            stop = (ea < 4 and lam >= 1) or (left == 0 and right > 3.5) or (right == 0 and left > 3)
            low = both and ea < 4 and lam < .99                          # 54쪽 결과 2
            sound = both and ((lam < 1 and ea > 3.5) or (lam > .99 and ea > 6))   # 54쪽 결과 1
            before, after = base(summary), refined(summary)
            assert after["hypothesis_status"] == before["hypothesis_status"]
            assert has(after, RESOURCE) is (low and not stop)
            assert has(after, UNRELIABLE) is (low and not stop)
            assert has(after, DEMAND) is ((low or sound) and not stop and adj_es > 9)
            assert "core.R" not in after["required_evidence"] and "R은 " not in dumps(after)
            if stop:
                assert after == before
            seen.add((low, sound, stop))
    assert len(seen) >= 2


# ── 개별 해석 ─────────────────────────────────────────

@pytest.mark.parametrize("adj_d,text", [("-1", STRUCTURED_1), ("-2", STRUCTURED), ("-4", STRUCTURED)])
@pytest.mark.parametrize("reliable", [True, False])
def test_structured_environment_is_part_of_the_adj_d_hypothesis(adj_d, text, reliable):
    context = refined(make_summary(adj_d=adj_d, **({} if reliable else LOW_EA)))
    hypothesis = context["active_hypothesis" if reliable else "qualified_hypothesis"]
    assert hypothesis["interpretation"].endswith(text)
    assert "함께 고려한다" not in dumps(context)
    assert any(x.startswith(UNRELIABLE) for x in hypothesis["limitations"]) is not reliable


@pytest.mark.parametrize("adj_d", ["0", "+1"])
def test_structured_environment_is_not_added_without_negative_adj_d(adj_d):
    context = refined(make_summary(adj_d=adj_d, **LOW_EA))
    assert "구조화" not in dumps(context)
    assert has(context, "Adj D가 0 이상이더라도 충분한 통제능력을 의미하지 않을 수 있다.")


def test_first_sentence_of_unreliable_risk_is_unchanged():
    """신뢰성이 낮은 Adj D=-3의 표현 강도는 전문가 답 전이므로 v16 문장을 그대로 둔다."""
    summary = make_summary(**LOW_EA, adj_d="-3", d="-4", es=16, adj_es=12)
    before, after = (f(summary)["qualified_hypothesis"]["interpretation"] for f in (base, refined))
    assert after == before + " " + STRUCTURED


@pytest.mark.parametrize("sum_c,applies", [(1, False), (2, False), (3, True), (6, True)])
def test_internalization_strength(sum_c, applies):
    context = refined(make_summary(sum_c=sum_c))
    assert has(context, "지나치게 안으로 담아 두고 있음을 시사한다") is applies
    assert has(context, "신체 증상이 실제로 있다고 단정하지 않는다") is applies
    assert not has(context, "억제하는 경향이 시사된다")


@pytest.mark.parametrize("path", ["core.Adj es", "core.R", "core.Adj D", "core.L", "core.EA", "core.EB.left"])
@pytest.mark.parametrize("value", [None, "-", -9.3])
def test_unusable_values_never_create_findings(path, value):
    summary = set_path(make_summary(**LOW_EA, adj_d="-2", adj_es=12), path, value)
    before, after = base(summary), refined(summary)
    assert after["hypothesis_status"] == before["hypothesis_status"]
    assert path not in after["required_evidence"]
    if path == "core.Adj es":
        assert not has(after, DEMAND)
    if path in ("core.L", "core.EA", "core.EB.left"):
        assert not has(after, RESOURCE) and not has(after, DEMAND)


# ── 모든 요약표에서 지켜야 할 성질 ─────────────────────────────

CASES = {**{f"row{i}": s for i, s in ROWS.items()},
         "low": make_summary(**LOW_EA, adj_d="-3", d="-4", es=16, adj_es=12, sum_c=4, sum_v=1, eb_left=6, eb_right=10),
         "low_plus": make_summary(**LOW_EA, adj_d="+1"), "high": make_summary(left=6, right=7, adj_es=12),
         "mixed_age": make_summary(left=3, right=3, lam=2.11, adj_es=12), "zero": make_summary(left=0, right=3)}


@pytest.mark.parametrize("name", CASES)
def test_invariants(name):
    summary = copy.deepcopy(CASES[name])
    before = base(summary)
    snapshot = copy.deepcopy(before)
    after = refine_control_context(before, summary)
    assert before == snapshot and summary == CASES[name]                 # 입력 불변
    assert set(after) == set(before)
    for key in ("hypothesis_status", "recent_control", "stopped", "unavailable_paths"):
        assert after[key] == before[key]
    added = set(after["required_evidence"]) - set(before["required_evidence"])
    assert added <= {"core.Adj es"} and set(before["required_evidence"]) - set(after["required_evidence"]) <= {"core.R"}
    observed = build(summary)["observed_evidence"]
    assert all(observed[p] == v for p, v in after["required_evidence"].items())
    items = [*after["findings"], *after["independent_findings"],
             *(after[k] for k in ("active_hypothesis", "qualified_hypothesis") if after[k])]
    for item in items:                                                   # 근거는 모두 필수 근거 안에 있다
        assert item["evidence"].items() <= after["required_evidence"].items()
        assert len(item["limitations"]) == len(set(item["limitations"]))
    assert set(ids(before)) - set(ids(after)) <= {"CONTROL_013"}
    assert set(ids(after)) - set(ids(before)) <= {"CONTROL_011", "CONTROL_027"}
    new_text = dumps(after)
    assert not [x for x in FORBIDDEN if x in new_text and x not in dumps(before)]


@pytest.mark.parametrize("name", CASES)
def test_generation_path_and_default_are_wired(name):
    summary = CASES[name]
    expected = {k: v for k, v in refined(summary).items() if k not in {"observed_evidence", "consistency_issues"}}
    if not expected["required_evidence"]:
        return
    response, client = generate(summary)
    system, user, _ = client.calls[0]
    assert section_json(user, "[최종 단계별 해석 결과]") == expected
    assert section_json(user, "[사용 가능한 근거 지표]") == expected["required_evidence"]
    assert system == load_report_prompt(ROOT / "prompts", 16).text and response.promptVersion == "v16"
    old = {k: v for k, v in base(summary).items() if k not in {"observed_evidence", "consistency_issues"}}
    assert section_json(generate(summary, "base")[1].calls[0][1], "[최종 단계별 해석 결과]") == old


def test_validator_follows_the_refined_evidence():
    low = CASES["low"]
    for kwargs in ({"drop": "core.EA"}, {"extra": {"core.R": 22}}):
        with pytest.raises(ReportError):
            generate(low, **kwargs)


def test_material_cannot_be_used_with_other_prompts():
    with pytest.raises(ValueError):
        asyncio.run(generate_report_draft(
            ReportDraftRequest(examId=1, summary=make_summary()), StubClient("{}"),
            load_report_prompt(ROOT / "prompts", 15), report_settings(provider="fake"), control_material="refined"))


def test_every_material_sentence_has_a_page():
    material = load_control_material()
    groups = [*material["findings"].values(), *material["rewritten_interpretations"].values(),
              *material["structured_environment"].values(), material["reliability_limit"], material["adj_es_limits"]]
    assert all(g["printed_pages"] and all(48 <= p <= 61 for p in g["printed_pages"]) for g in groups)


def test_replaced_sentences_still_exist_in_the_engine():
    """v16 문구가 바뀌면 제거 규칙이 조용히 헛돌게 되므로 원문이 실제로 있는지 확인한다."""
    sources = (ROOT / "app" / "report_interpretation_v2.py").read_text(encoding="utf-8") + \
        (ROOT / "report_knowledge" / "control_v2.json").read_text(encoding="utf-8")
    material = load_control_material()
    for text in [*material["internal_procedure_sentences"], *material["reliability_limit"]["replaces"],
                 *(x["replaces"] for x in material["structured_environment"].values())]:
        assert text in sources


def test_new_rule_id_cannot_leak_into_the_body():
    summary = CASES["low"]
    evidence = refined(summary)["required_evidence"]
    body = "CONTROL_027에 따른다. " + " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items())
    client = StubClient(dumps({"content": body, "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    with pytest.raises(ReportError) as e:
        asyncio.run(generate_report_draft(
            ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", 16),
            report_settings(provider="fake", backoff=0), control_material="refined"))
    assert "내부 식별자" in e.value.message
