"""G(v21-g) 회귀 테스트. 합성 요약표와 가짜 AI만 쓴다(네트워크, 비용, 실제 사례 없음).

- 올바른 글이 막히지 않는가(오탐), 틀린 문장이 조용히 통과하지 않는가(미탐)
- 계획의 문구를 그대로 쓴 가짜 AI의 글이 뜻 검사를 통과하는가
- 빠지거나 틀린 지표를 조용히 넘기지 않는가
글은 AI가 교재에 맞추어 쓴 것이고 전문가 검토는 받지 않았다.
"""
import asyncio
import json
import random

import pytest

from app import report as rp, report_g, report_relations as rel
from app.report_narrative import d_score


def summary(M=6, C=3.5, FM=4, m=1, Cp=1, T=1, V=0, Y=1, R=24, L=0.5, cdi=0, ego=0.42, pure_c=0, **core):
    """합이 맞는 요약표를 계산한다."""
    es, ea = FM + m + Cp + T + V + Y, M + C
    adj = es - max(m - 1, 0) - max(Y - 1, 0)
    text = lambda x: str(int(x)) if x == int(x) else str(x)
    body = {"R": R, "L": L, "EB": {"left": text(M), "right": text(C)}, "EA": text(ea), "eb": {"left": FM + m, "right": Cp + T + V + Y},
            "es": es, "D": str(d_score(ea - es)), "Adj es": adj, "Adj D": str(d_score(ea - adj)),
            "FM": FM, "m": m, "SumC'": Cp, "SumT": T, "SumV": V, "SumY": Y}
    return {"core": body | core, "affect": {"Pure C": pure_c}, "ideation": {"M-": 0, "Mnone": 0}, "selfPerception": {"3r+(2)/R": ego},
            "specialIndices": {"CDI": {"score": cdi}, "DEPI": {"score": 2, "positive": False}, "S-CON": {"score": 3, "positive": False}}}


CASES = {
    "similar": summary(),
    "rich": summary(M=5, C=7.5, R=30),
    "demand": summary(M=3, C=5, FM=7, Cp=3, R=27),
    "flooded": summary(M=0, C=6, m=2, Y=2, R=23, L=0.64, cdi=3, pure_c=1),
    "no_effect": summary(M=4, C=7, FM=5, Cp=4, L=0.72),
    "tolerant": summary(M=4, C=4, FM=2, Y=0),
    "age_high": summary(M=5, C=5, FM=3),
    "loss": summary(M=4, C=4, FM=4, Cp=2, T=3, V=1, m=1, Y=1),
}
GOOD = {
    "similar": "내담자의 통제능력과 스트레스 내성은 대부분의 사람과 비슷한 수준으로 보인다(Adj D=0).",
    "rich": "내담자는 평소 스트레스를 견디는 힘이 대부분의 사람보다 강하며, 통제와 관련된 문제를 겪을 가능성이 적다(Adj D=1). 활용할 수 있는 심리적 자원이 풍부하며(EA=12.5), 이러한 자원이 강한 스트레스 내성을 뒷받침하여 행동을 뜻대로 조절하는 힘이 큰 것으로 보인다(EA=12.5, Adj D=1). 다만 자원이 많다는 것이 그 자원을 효율적으로 사용한다거나 잘 적응한다는 뜻은 아니다.",
    "demand": "내담자는 만성적으로 자극이 지나쳐 통제력과 스트레스 대처 능력이 기대에 못 미치는 것으로 보인다(Adj D=-1). 활용할 자원은 부족하지 않으나 내적 요구가 보통 수준보다 많고 심리적으로 복잡한 상태일 수 있다. 따라서 통제의 어려움은 자원 부족보다 많은 내적 요구와 관련될 가능성이 있으며, 원인을 확정할 수는 없다(EA=8, Adj es=13, Adj D=-1). 내담자는 충분히 심사숙고하지 않고 결정하거나 행동하는 경향이 있을 수 있으며, 스트레스가 더해지면 통제 문제에 더 취약해질 수 있다. 다만 상황이 구조화되고 요구가 분명할 때는 이러한 문제가 거의 드러나지 않을 수 있다.\n\n내담자는 평소보다 사고가 산만하고 예측하기 어려운 것으로 보인다. 이는 보통 충족되지 않은 욕구가 많을 때 나타나며, 신중한 사고를 방해하고 때로 주의와 집중을 떨어뜨릴 수 있다(FM=7). 또한 표현하고 싶은 감정을 지나치게 내면화하는 것으로 보이며, 이로 인해 불안, 슬픔, 긴장, 걱정이나 신체 증상이 나타날 수 있다(SumC'=3).",
    "flooded": "내담자는 강한 정서를 효율적으로 처리하지 못해 감정에 압도된 상태인 것으로 보인다(EB=0:6). 이로 인해 의사결정을 할 때 주의를 집중하기 어렵고, 생각이나 행동이 충동적으로 나타날 가능성이 높아지며, 현재 행동 조절이 불안정할 수 있다. 이는 오래된 성격 특성이라기보다 일시적인 상태로 보인다. 최근의 자극 요구가 활용할 수 있는 자원을 넘어서면서 과부하와 행동 조절의 어려움이 나타날 수 있다(D=-1).\n\n평소의 통제능력은 이 결과로 판단하지 않는다.",
    "no_effect": "내담자는 대부분의 사람과 비슷한 정도의 통제능력과 스트레스 내성을 가지고 있을 가능성이 있다(Adj D=0). 내담자는 기대할 수 있는 것보다 많은 내적 요구를 경험하고 있으며 심리적으로 복잡한 상태일 수 있으나, 이것이 통제능력에 뚜렷한 영향을 미치지는 않는 것으로 보인다(Adj es=12). 또한 표현하고 싶은 감정을 지나치게 내면화하는 것으로 보이며, 그에 따라 불안, 슬픔, 긴장, 걱정 또는 신체 증상이 나타날 수 있다(SumC'=4).",
    "tolerant": "내담자는 스트레스를 견디는 힘과 행동을 조절하는 능력이 대부분의 사람보다 높을 가능성이 있다(Adj D=1). 다만 이는 실제로 견디는 힘이 커서라기보다 내적 요구가 적기 때문일 수 있다(Adj es=5). 또한 스트레스를 견디는 힘이 강하다는 것이 잘 적응하고 있다는 뜻은 아니다.",
    "age_high": "내담자는 스트레스를 견디는 힘과 행동을 조절하는 능력이 대부분의 사람보다 높을 가능성이 있다(Adj D=1). 다만 스트레스를 견디는 힘이 강하다고 해서 잘 적응하고 있다는 뜻은 아니다. 내담자가 성인이나 청소년이라면 자원은 기대 범위 안에 있으나, 더 어린 아동이라면 기대를 웃도는 수준일 수 있다. 연령을 모르는 현재로서는 어느 쪽인지 정할 수 없다(EA=10).",
}


def draft(content, plan):
    scores = [{"name": k, "value": v} for k, v in plan["must"].items()]
    return json.dumps({"content": content, "evidenceScores": [{"section": "통제", "scores": scores}]}, ensure_ascii=False)


def judge(case, content):
    """막은 이유와 확인 표시."""
    plan = report_g.prepare(CASES[case])[1]
    try:
        return [], [x["code"] for x in report_g.check(draft(content, plan), plan)[1]]
    except rp.RelationsRejected as e:
        return e.codes, []


def fake(case_summary):
    user, plan = report_g.prepare(case_summary)
    client = rp.FakeReportClient(rp.report_settings(provider="fake"))
    return asyncio.run(client.complete("", user)).text, plan


# ── 올바른 글 ─────────────────────────────────────
@pytest.mark.parametrize("case", GOOD)
def test_correct_report_is_not_blocked(case):
    assert judge(case, GOOD[case])[0] == []


# ── 틀린 글: 같은 요약표의 올바른 글에서 한 곳만 바꾼다 ─────────
@pytest.mark.parametrize("case,old,new,code", [
    ("demand", "기대에 못 미치는", "기대를 웃도는", "OPPOSITE"),
    ("demand", "통제력과 스트레스 대처 능력이 기대에 못 미치는", "통제력이 대부분의 사람보다 높은", "OPPOSITE"),
    ("demand", "원인을 확정할 수는 없다", "내적 요구가 많은지는 확정할 수 없다", "NEEDLESS_WITHHOLD"),
    ("demand", "못 미치는 것으로 보인다", "못 미치는 것이 분명하다", "TOO_CERTAIN"),
    ("flooded", "이로 인해 의사결정", "어려운 성장 과정으로 인해 의사결정", "OUTSIDE"),
    ("similar", "대부분의 사람과 비슷한 수준으로", "대부분의 사람보다 높은 수준으로", "OPPOSITE"),
    ("no_effect", "비슷한 정도의", "낮은 정도의", "OPPOSITE"),
    ("tolerant", "대부분의 사람보다 높을 가능성이 있다", "초기 추정보다 나은 수준일 가능성이 있다", "OPPOSITE"),
])
def test_reversed_meaning_is_blocked(case, old, new, code):
    assert old in GOOD[case]
    assert code in judge(case, GOOD[case].replace(old, new))[0]


@pytest.mark.parametrize("sentence", [
    "내담자는 지능이 낮은 편이다.", "내담자는 대인관계에서 의존적이다.", "과거에 충동적인 폭력 행동을 한 적이 있다.",
    "내담자는 최근 가까운 사람을 잃어 박탈감을 느낀다.", "내담자는 우울장애로 진단된다.", "내담자가 통제력을 잃을 것이 확실하다."])
@pytest.mark.parametrize("case", ["demand", "flooded", "rich"])
def test_unsupported_sentence_is_blocked(case, sentence):
    assert judge(case, GOOD[case] + " " + sentence)[0]


@pytest.mark.parametrize("sentence", ["내담자는 최근 가까운 사람을 잃어 박탈감을 느낀다.", "최근의 상실 때문에 내담자의 통제력이 약해졌다."])
def test_event_needs_its_own_condition(sentence):
    """상실이 계획에 있어도 다른 문장의 조건이 이 문장까지 덮어 주지는 않는다."""
    raw, plan = fake(CASES["loss"])
    report_g.check(raw, plan)
    d = json.loads(raw)
    d["content"] += ". " + sentence
    with pytest.raises(rp.RelationsRejected):
        report_g.check(json.dumps(d, ensure_ascii=False), plan)


@pytest.mark.parametrize("sentence", ["내담자는 상상력이 풍부하다.", "내담자는 경제적으로 어려운 처지에 있다."])
def test_sentence_outside_the_plan_is_at_least_shown(sentence):
    codes, notes = judge("rich", GOOD["rich"] + " " + sentence)
    assert codes or "UNGROUNDED" in notes


# ── 가짜 AI와 무작위 요약표 ─────────────────────────────
def random_summary(r):
    pick = lambda values, weights: r.choices(values, weights)[0]
    s = summary(M=r.randint(0, 9), C=r.randint(0, 16) / 2, FM=r.randint(0, 8), m=pick(range(6), (30, 25, 20, 12, 8, 5)), Cp=r.randint(0, 6),
                T=pick(range(4), (35, 40, 18, 7)), V=pick(range(4), (60, 25, 10, 5)), Y=pick(range(7), (30, 20, 18, 12, 8, 7, 5)),
                R=r.choice([12, 15, 17, 20, 24, 35]), L=r.choice([0.3, 0.55, 0.95, 1.2]), cdi=r.randint(0, 5),
                ego=r.choice([0.2, 0.33, 0.45, 0, "-"]), pure_c=pick(range(3), (75, 20, 5)))
    s["ideation"] = {"M-": pick(range(3), (80, 15, 5)), "Mnone": pick(range(2), (95, 5))}
    return s


@pytest.mark.parametrize("seed", range(5))
def test_fake_client_passes_on_random_summaries(seed):
    r, failed = random.Random(seed), []
    for _ in range(60):
        s = random_summary(r)
        raw, plan = fake(s)
        try:
            report_g.check(raw, plan)
        except rp.RelationsRejected as e:
            failed.append((e.codes, e.problems, s["core"]))
    assert not failed, f"{len(failed)}/60 {failed[0]}"


# ── 빠지거나 틀린 지표 ─────────────────────────────────
RECENT = summary(M=4, C=3, FM=6, m=3, Cp=3, V=2, Y=2, cdi=3, ego=0.23, pure_c=1)


@pytest.mark.parametrize("bad", [None, "-", "abc", -1])
@pytest.mark.parametrize("section,name,finding", [
    ("core", "FM", "SCATTERED"), ("core", "SumC'", "HELD_IN"), ("core", "m", "SPREAD"), ("core", "SumY", "SPREAD"),
    ("core", "eb", None), ("affect", "Pure C", "IMPULSE_IN_AFFECT"), ("ideation", "M-", None)])
def test_missing_score_is_told(section, name, finding, bad):
    s = json.loads(json.dumps(RECENT))
    if finding:
        assert finding in {i["id"] for i in report_g.prepare(s)[1]["items"]}
    s[section][name] = bad
    plan = report_g.prepare(s)[1]
    assert finding not in {i["id"] for i in plan["items"]}
    [text] = [x["text"] for x in plan["reviews"] if x["title"] == "미확인 지표"]
    assert name in text


def test_zero_is_not_missing():
    plan = report_g.prepare(summary(FM=0, m=0, Cp=0, Y=0))[1]
    assert plan["decision"]["missing"] == []


@pytest.mark.parametrize("m", [0, 1, 2])
@pytest.mark.parametrize("y", [0, 1, 2])
def test_adjusted_demand_boundaries_with_half_point_resources(m, y):
    s = summary(m=m, Y=y)
    plan = report_g.prepare(s)[1]
    assert not plan["decision"]["stopped"]
    assert float(s["core"]["EA"]) == 9.5
    assert float(s["core"]["EB"]["right"]) == 3.5


@pytest.mark.parametrize("path,label", [
    (("eb", "left"), "eb 왼쪽"), (("eb", "right"), "eb 오른쪽"),
    (("es",), "es"), (("Adj es",), "Adj es"),
])
def test_single_inconsistent_total(path, label):
    s = summary()
    core = s["core"]
    target = core["eb"] if len(path) == 2 else core
    target[path[-1]] += 0.5 if path == ("eb", "right") else 1
    with pytest.raises(rel.SummaryInputError, match=f"^{label} 값"):
        report_g.prepare(s)


@pytest.mark.parametrize("side", ["left", "right"])
def test_partial_eb_is_reported_without_reconstructing_it(side):
    s = summary()
    del s["core"]["eb"][side]
    plan = report_g.prepare(s)[1]
    assert "eb" in plan["decision"]["missing"]
    assert f"core.eb.{side}" not in plan["decision"]["observed"]


@pytest.mark.parametrize("name", ["m", "SumY", "Mnone", "R"])
@pytest.mark.parametrize("active", [True, False])
def test_deleted_conditional_score(name, active):
    s = json.loads(json.dumps(RECENT)) if active else summary()
    if name == "R":
        s["core"]["L"] = 1 if active else 0.5
    del s["ideation" if name == "Mnone" else "core"][name]
    plan = report_g.prepare(s)[1]
    assert (name in plan["decision"]["missing"]) == active


@pytest.mark.parametrize("part", ["FM", "m", "SumC'", "SumT", "SumV", "SumY"])
def test_incomplete_components_skip_new_checks(part):
    s = summary()
    s["core"][part] = None
    s["core"]["eb"]["right"] += 0.5
    assert not report_g.prepare(s)[1]["decision"]["stopped"]


def test_stopped_report_ignores_new_totals_but_keeps_required_validation():
    s = summary(M=1, C=2, L=1)
    user, plan = report_g.prepare(s)
    assert plan["decision"]["stopped"]
    s["core"]["eb"]["right"] += 0.5
    assert report_g.prepare(s)[0] == user
    del s["core"]["EA"]
    with pytest.raises(rel.SummaryInputError):
        report_g.prepare(s)


@pytest.mark.parametrize("name", ["FM", "m", "SumC'", "SumY"])
def test_wrong_part_is_rejected_before_the_llm(name):
    s = summary()
    s["core"][name] += 3
    with pytest.raises(rel.SummaryInputError):
        report_g.prepare(s)


def test_base_mode_does_not_load_g_modules():
    import subprocess
    import sys
    code = "import sys, app.report, app.report_judge; print([m for m in sys.modules if m in ('app.report_meaning','app.report_decision','app.report_plan','app.report_g')])"
    assert subprocess.run([sys.executable, "-c", code], capture_output=True, text=True).stdout.strip() == "[]"
