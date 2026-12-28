"""해석 자료 2차 후보(control_material="refined2") 검증. 합성 자료와 StubClient만 쓰며 외부 호출이 없다.

기대값은 『로르샤하 해석 입문』의 숫자를 직접 옮겨 적었고 운영 코드나 지식 파일에서 가져오지 않는다.
실제 LLM이 이 자료로 어떤 글을 쓰는지는 이 파일로 검증되지 않는다.
"""
import asyncio
import copy
import itertools
import json
from pathlib import Path

import pytest

from app.config import ROOT
from app.report import ReportError, generate_report_draft, report_settings
from app.report_control_material import refine_control_context
from app.report_control_material_v2 import load_control_material_v2, refine_control_context_v2
from app.report_interpretation_v2 import build_control_report_context_v2 as build, prepare_report_context_v16
from app.report_prompts import load_report_prompt
from app.report_schemas import ReportDraftRequest
from tests.v12_support import LABELS, StubClient, dumps, make_summary, offline, section_json, set_path  # noqa: F401

ROWS = {r["index"]: r["summary"] for r in json.loads(
    (Path(__file__).parent / "data" / "backend_v12_summaries.json").read_text(encoding="utf-8"))}

RISK = "스트레스를 받으면 통제력을 잃고 혼란을 겪을 위험이 매우 높다."
STRONG = "대부분의 사람보다 스트레스에 대한 내성이 강하고"
CHRONIC = "능력이 기대되는 수준보다 낮은 것으로 보인다."
RICH = "활용할 수 있는 심리적 자원이 풍부하다."
AGE = "활용할 수 있는 심리적 자원이 충분한지는 연령에 따라 판단이 달라지므로"
DEMAND = "감당해야 하는 내적 요구가 보통보다 많고"
NOT_LOW = "통제능력을 평가할 수 없다는 것이 통제능력이 낮다는 뜻은 아니다."
FEW, ENOUGH = "전체 반응 수(R)도 적어", "적은 편은 아니지만"
NO_LEVEL = "심리적 자원이 많다, 보통이다, 적다고 쓰지 않는다."
# 전문가 답을 기다리는 내용. 본문용 자료에 나오면 안 된다.
PENDING = ("과소", "과대", "실제보다", "보수적", "최근의 상실", "상황적 스트레스", "회피", "방어", "성인이라면")
# 모델에게 하는 말. 본문용 자료에 남으면 보고서로 새어 나온다.
INSTRUCTION = ("단정하지", "확정하지", "추정하지", "쓰지 않는다", "말하지 않는다", "복원하지", "사용하지", "제한한다.",
               "검토한다", "고려한다", "확정된 것은 아니다", "신뢰할 수 있는 자원량", "Do not", "초기 가설")


def base(summary):
    return prepare_report_context_v16(build(summary), summary)


def v1(summary):
    return refine_control_context(base(summary), summary)


def v2(summary):
    return refine_control_context_v2(base(summary), summary)


def holders(context):
    return [context, *context["findings"], *context["independent_findings"],
            *(context[k] for k in ("active_hypothesis", "qualified_hypothesis", "recent_control") if context[k])]


def report_text(context):
    """본문에 쓰이라고 주는 글(해석과 제한)만 모은다."""
    return "\n".join(t for h in holders(context) for t in [h.get("interpretation", ""), *h["limitations"]])


def writer(context):
    return context.get("writer_only", {}).get("rules", [])


def generate(summary, material="refined2", body=None, extra=None, drop=None):
    evidence = {**{"base": base, "refined": v1, "refined2": v2}[material](summary)["required_evidence"], **(extra or {})}
    values = " ".join(f"{LABELS[p]}은 {v}이다." for p, v in evidence.items() if p != drop)
    client = StubClient(dumps({"content": (body or "내담자의 통제 양상을 기술한다.") + " " + values, "evidenceScores": [
        {"section": "통제", "scores": [{"name": k, "value": v} for k, v in evidence.items()]}]}))
    response = asyncio.run(generate_report_draft(
        ReportDraftRequest(examId=1, summary=summary), client, load_report_prompt(ROOT / "prompts", 16),
        report_settings(provider="fake", backoff=0), control_material=material))
    return response, client


# ── 경계값: EB 양쪽 > 0에서 EA, Lambda, Adj D의 격자 ────────────────────

@pytest.mark.parametrize("lam", [0.3, 0.98, 0.99, 1.0, 1.5])
@pytest.mark.parametrize("adj_d", ["-2", "-1", "0", "+1"])
def test_grid_matches_textbook_conditions(lam, adj_d):
    d = int(adj_d)
    for half in range(3, 29):
        ea = half / 2
        left = int(ea // 2) or 1
        summary = make_summary(left=left, right=ea - left, lam=lam, adj_d=adj_d, adj_es=7)
        text, context = report_text(v2(summary)), v2(summary)
        stop = ea < 4 and lam >= 1                                       # 54쪽 결과 4
        sound = (lam < 1 and ea > 3.5) or (lam > .99 and ea > 6)         # 54쪽 결과 1
        assert (RISK in text) is (sound and d <= -2), ea                 # 49쪽 결과 5
        assert (CHRONIC in text) is (sound and d == -1), ea              # 49쪽 결과 4
        assert (RICH in text) is (sound and ea > 11), ea                 # 50쪽: 성인 상한 11이 가장 높다
        assert (STRONG in text) is (sound and ea > 11 and d > 0), ea     # 48쪽 결과 3, 51쪽 결과 4
        assert (AGE in text) is (sound and 4 <= ea < 7 and d >= 0), ea   # 50쪽 하한 4, 6, 7과 52쪽 결과 6
        assert (NO_LEVEL in writer(context)) is (sound and ea <= 11), ea
        assert (NOT_LOW in text) is stop, ea
        assert ("core.R" in context["required_evidence"]) is stop, ea


@pytest.mark.parametrize("r,few", [(14, True), (16, True), (17, False), (18, False)])
def test_stop_explains_reason_and_r(r, few):
    """54쪽 결과 4: 17개 미만이면 더 그렇지만 어느 쪽이든 평가를 포기한다."""
    context = v2(make_summary(left=2, right=1, lam=1.83, r=r, adj_d="0", cdi=4))
    text = report_text(context)
    assert (FEW in text, ENOUGH in text) == (few, not few)
    assert context["required_evidence"]["core.R"] == r and context["findings"][0]["evidence"]["core.R"] == r
    assert context["stopped"] and context["active_hypothesis"] is None and len(context["findings"]) == 1
    assert "core.Adj D" not in context["required_evidence"] and "specialIndices.CDI.score" not in context["required_evidence"]
    assert any("CDI" in x for x in writer(context))


@pytest.mark.parametrize("r", [None, "-", -1, 17.5])
def test_stop_without_usable_r_still_explains(r):
    context = v2(make_summary(left=2, right=1, lam=1.2, r=r))
    text = report_text(context)
    assert "core.R" not in context["required_evidence"] and FEW not in text and ENOUGH not in text and NOT_LOW in text


@pytest.mark.parametrize("adj_es,high", [(4, False), (9, False), (10, True), (13, True)])
@pytest.mark.parametrize("left,right", [(3, 3.5), (2, 1.5), (7, 5.5)])
def test_high_demand_boundary(adj_es, high, left, right):
    context = v2(make_summary(left=left, right=right, adj_es=adj_es, adj_d="-1"))
    assert (DEMAND in report_text(context)) is high                      # 57쪽: 보통 5~9


# ── 신뢰성이 낮은 해석과 보류 사항 ─────────────────────────────

@pytest.mark.parametrize("adj_d", ["-3", "-2", "-1", "0", "+1"])
def test_unreliable_adj_d_is_not_strengthened(adj_d):
    summary = make_summary(left=2, right=1.5, lam=0.57, adj_d=adj_d, d="-4", adj_es=12)
    before, after = v1(summary)["qualified_hypothesis"], v2(summary)["qualified_hypothesis"]
    assert after["interpretation"] == before["interpretation"] and after["evidence"] == before["evidence"]
    assert "매우 높다" not in dumps(v2(summary)) and "core.D" not in v2(summary)["required_evidence"]
    assert any("Adj D를 신뢰하기 어려우므로" in x for x in after["limitations"])
    assert "통제능력에 관한 이 내용을 확정된 소견으로 쓰지 않는다." in writer(v2(summary))


def test_positive_adj_d_is_not_strengthened_when_resources_may_be_low():
    """51쪽 결과 2, 52쪽 결과 6: 자원이 평균 이하일 수 있으면 +인 Adj D를 그대로 믿지 않는다."""
    assert v2(make_summary(left=3, right=3, adj_d="+1"))["active_hypothesis"]["interpretation"] == \
        v1(make_summary(left=3, right=3, adj_d="+1"))["active_hypothesis"]["interpretation"]


@pytest.mark.parametrize("adj_d,shown", [("-1", False), ("0", True), ("+1", True)])
def test_distress_limit_is_kept_somewhere(adj_d, shown):
    context = v2(make_summary(adj_d=adj_d, eb_left=2, eb_right=6))
    text = "주관적 불편감이 반드시 통제능력의 저하를 의미하지는 않는다."
    assert (text in report_text(context)) is shown and (text in writer(context)) is not shown


def test_adaptation_limit_is_said_once():
    for left, right in ((7, 5.5), (4, 4)):
        assert report_text(v2(make_summary(left=left, right=right, adj_d="+1"))).count("적응하고 있") == 1


# ── 모든 요약표와 넓은 격자에서 지켜야 할 성질 ───────────────────────

def _grid():
    for left, right, lam, adj_d, big in itertools.product(
            (0, 1, 2, 4, 7), (0, 1.5, 4, 6), (0.5, 1.2), ("-3", "-1", "0", "+1"), (False, True)):
        extra = dict(eb_left=2, eb_right=9, es=16, adj_es=12, fm=1, sum_c=4, sum_v=1, sum_t=2, cdi=4) if big else {}
        yield make_summary(left=left, right=right, lam=lam, adj_d=adj_d, **extra)
    yield make_summary(left=3, right=3, adj_d=None, eb_right=9, sum_v=1)
    yield make_summary(left=3, right=3, lam=None, eb_right=9, sum_c=4, sum_v=1, sum_t=2)
    yield make_summary(left=3, right=3, cdi=None)
    yield make_summary(left=3, right=3, ea="9", fm=7, sum_v=1)


CASES = [*ROWS.values(), *_grid()]


def test_invariants_everywhere():
    for summary in CASES:
        original = copy.deepcopy(summary)
        before = base(summary)
        snapshot = copy.deepcopy(before)
        first, after = v1(summary), refine_control_context_v2(before, summary)
        assert before == snapshot and summary == original
        assert set(after) - set(before) <= {"writer_only"} and set(before) <= set(after)
        for key in ("hypothesis_status", "stopped", "unavailable_paths"):
            assert after[key] == before[key]
        # 필수 근거는 1차와 같고, 평가 중단일 때 R만 더한다
        added = set(after["required_evidence"]) - set(first["required_evidence"])
        assert set(first["required_evidence"]) <= set(after["required_evidence"])
        assert added <= ({"core.R"} if after["hypothesis_status"] == "abandoned" else set())
        observed = build(summary)["observed_evidence"]
        assert all(observed[p] == v for p, v in after["required_evidence"].items())
        used = {}
        for h in holders(after)[1:]:
            assert h["evidence"].items() <= after["required_evidence"].items()
            used.update(h["evidence"])
        if after["hypothesis_status"] in ("supported", "abandoned", "discarded"):
            assert used == after["required_evidence"]                    # 해석 없이 떠도는 근거가 없다
        ids = lambda c: {f["rule_id"] for f in c["findings"]}
        assert ids(first) - ids(after) <= {"CONTROL_012"} and ids(after) - ids(first) <= {"CONTROL_028"}
        text = report_text(after)
        assert not [x for x in PENDING if x in text], text
        if after["recent_control"]:                                      # 폐기 유형의 D 문장은 전문가 답 전이라 v16 그대로다
            assert after["recent_control"]["interpretation"] == before["recent_control"]["interpretation"]
            text = text.replace(after["recent_control"]["interpretation"], "")
        assert not [x for x in INSTRUCTION if x in text and "CONTROL_012" not in ids(after)], text


def test_no_prohibition_is_lost():
    """1차의 제한은 본문용, 작성자용, 소견 문장 가운데 하나로 반드시 남는다."""
    material = load_control_material_v2()
    split, moved = material["split_limitations"], material["writer_only_limitations"]
    special, seen = material["context_dependent_limitations"], set()
    for summary in CASES:
        first, after = v1(summary), v2(summary)
        text, rules = report_text(after), writer(after)
        for limit in {x for h in holders(first) for x in h["limitations"]}:
            seen.add(limit)
            if limit in material["replaced_by_interpretation"] and "통제의 어려움도 함께 나타날 수 있다" in text:
                continue
            if limit in split:
                assert split[limit]["report"] in text and split[limit]["writer_only"] in rules
            elif limit in moved:
                gone = limit.startswith("통제능력에 관한 초기 가설이") and first["hypothesis_status"] == "supported"
                assert (moved[limit] or limit) in rules or (gone and any("확정되었는지는" in x for x in rules))
            elif limit == special["adaptation"]:
                assert special["adaptation_report"] in text or limit in rules
            else:
                assert limit in text or limit in rules
    assert set(split) <= seen, set(split) - seen                         # 1차 문구가 바뀌면 헛도는 항목을 잡는다
    assert set(moved) <= seen, set(moved) - seen


@pytest.mark.parametrize("path", ["core.Adj D", "core.L", "core.EA", "core.EB.left", "core.Adj es", "core.R"])
@pytest.mark.parametrize("value", [None, "-", -9.3])
def test_unusable_values_never_create_findings(path, value):
    summary = set_path(make_summary(left=7, right=5.5, adj_d="-2", adj_es=12), path, value)
    context = v2(summary)
    text = report_text(context)
    assert path not in context["required_evidence"]
    if path in ("core.L", "core.EA", "core.EB.left"):
        assert not any(x in text for x in (RISK, RICH, DEMAND, AGE))
    if path == "core.Adj D":
        assert RISK not in text and context["active_hypothesis"] is None


# ── 생성 경로 ────────────────────────────────────────

@pytest.mark.parametrize("index", ROWS)
def test_generation_path_and_other_materials_are_unchanged(index):
    summary = ROWS[index]
    keep = lambda c: {k: v for k, v in c.items() if k not in {"observed_evidence", "consistency_issues"}}
    if not v2(summary)["required_evidence"]:
        return
    for material, build_context in (("base", base), ("refined", v1), ("refined2", v2)):
        response, client = generate(summary, material)
        system, user, _ = client.calls[0]
        assert section_json(user, "[최종 단계별 해석 결과]") == keep(build_context(summary))
        assert system == load_report_prompt(ROOT / "prompts", 16).text and response.promptVersion == "v16"


def test_report_sentences_pass_the_output_checks():
    """모델이 본문용 문장을 그대로 옮겨도 숫자와 내부 정보 검사에 걸리지 않아야 한다."""
    for summary in CASES[::3] + [make_summary(left=2, right=1, lam=1.5, r=r) for r in (15, 17)]:
        context = v2(summary)
        if context["required_evidence"] and context["hypothesis_status"] in ("supported", "abandoned", "discarded"):
            generate(summary, body=report_text(context).replace("\n", " "))


def test_validator_follows_the_new_evidence():
    stopped = make_summary(left=2, right=1, lam=1.5, r=15)
    for kwargs in ({"drop": "core.R"}, {"extra": {"core.Adj D": "0"}}, {"body": "writer_only에 따른다."},
                   {"body": "CONTROL_028에 따른다."}):
        with pytest.raises(ReportError):
            generate(stopped, **kwargs)


def test_material_cannot_be_used_with_other_prompts():
    with pytest.raises(ValueError):
        asyncio.run(generate_report_draft(
            ReportDraftRequest(examId=1, summary=make_summary()), StubClient("{}"),
            load_report_prompt(ROOT / "prompts", 15), report_settings(provider="fake"), control_material="refined2"))


def test_every_clinical_sentence_has_a_page():
    m = load_control_material_v2()
    groups = [*m["supported_hypotheses"].values(), m["high_tolerance"], *m["findings"].values(),
              *m["rewritten_interpretations"].values(), m["stopped_evaluation"], m["resource_level"], m["reliability"],
              m["context_dependent_limitations"]]
    assert all(g["printed_pages"] and all(48 <= p <= 60 for p in g["printed_pages"]) for g in groups)
