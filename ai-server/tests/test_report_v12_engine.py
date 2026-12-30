"""control_v2 해석 엔진 독립 검증. 기대값은 지식 JSON을 다시 읽지 않고 이 파일에 직접 적는다.

규칙대로 동작하는지만 본다. 임상적 타당성을 검증하는 시험이 아니다.
"""
import copy
import itertools
import json
import math

import pytest

import app.report_interpretation_v2 as engine
from app.interpretation_rules_v2 import combine_results, compare_values, evaluate_condition_v2, to_number
from app.report_interpretation_v2 import build_control_report_context_v2 as build
from app.report_interpretation_v2 import interpret_control_v2 as interpret
from tests.v12_support import make_summary, offline, set_path  # noqa: F401

AGE_RULES = {6, 7, 8, 9, 10, 11, 14, 18, 19, 20}
STOP_RULES = {15, 16, 17}
OBSERVED = {
    "core.Adj D", "core.EA", "core.EB.left", "core.EB.right", "core.L", "core.R", "core.Adj es", "core.D",
    "core.es", "core.eb.left", "core.eb.right", "core.FM", "core.SumC'", "core.SumV", "core.SumT",
    "specialIndices.CDI.score",
}


def rid(n):
    return f"CONTROL_{n:03d}"


def ids(items):
    return {int(item["rule_id"][-3:]) for item in items}


def matched(summary):
    return {int(e["rule_id"][-3:]) for e in interpret(summary)["evaluations"] if e["matched"] is True}


def raw_knowledge():
    return json.loads(engine.KNOWLEDGE_PATH.read_text(encoding="utf-8"))


def patch_rules(monkeypatch, edit):
    data = raw_knowledge()
    edit({int(r["rule_id"][-3:]): r for r in data["rules"]})
    monkeypatch.setattr(engine, "load_control_knowledge_v2", lambda: data)


# ── 규칙 파일 ──────────────────────────────────────────────

def test_knowledge_has_26_unique_rules_and_no_duplicate_json_keys():
    def no_dup(pairs):
        keys = [k for k, _ in pairs]
        assert len(keys) == len(set(keys)), keys
        return dict(pairs)

    data = json.loads(engine.KNOWLEDGE_PATH.read_text(encoding="utf-8"), object_pairs_hook=no_dup)
    assert [r["rule_id"] for r in data["rules"]] == [rid(n) for n in range(1, 27)]


def test_rule_types_steps_and_flags():
    steps = {}
    for rule in raw_knowledge()["rules"]:
        n = int(rule["rule_id"][-3:])
        steps.setdefault(rule["step"], set()).add(n)
        assert type(rule["step"]) is int
        assert isinstance(rule["interpretation"], str) and rule["interpretation"].strip()
        assert rule["clinical_review_status"] == "pending"
        assert (rule.get("requires_age", False) is True) == (n in AGE_RULES)
        assert (rule.get("automatic_application") is False) == (n in AGE_RULES)
        assert (rule.get("stop_cluster", False) is True) == (n in STOP_RULES)
    assert steps == {1: set(range(1, 6)), 2: set(range(6, 12)), 3: set(range(12, 18)),
                     4: {18, 19, 20}, 5: set(range(21, 27))}


def test_condition_tree_is_well_formed():
    def walk(node):
        if "items" in node:
            assert node["operator"] in {"and", "or"} and node["items"]
            for item in node["items"]:
                walk(item)
            return
        assert node["operator"] in {"eq", "ne", "gt", "ge", "lt", "le", "in"}
        assert node["path"] in OBSERVED or node["path"].startswith(("normative.", "assessment."))
        assert ("value" in node) != ("value_path" in node)
        if node["path"] in OBSERVED and "value" in node:
            assert type(node["value"]) in (int, float)

    for rule in raw_knowledge()["rules"]:
        walk(rule["conditions"])


@pytest.mark.parametrize("edit", [
    lambda d: d["rules"].pop(),
    lambda d: d["rules"].append(copy.deepcopy(d["rules"][0])),
    lambda d: d["rules"][1].update(rule_id="CONTROL_001"),
    lambda d: d["rules"][1].update(rule_id="CONTROL_099"),
    lambda d: d.update(schema_version="1.0"),
    lambda d: d.update(cluster="affect"),
], ids=["missing", "extra", "duplicate", "unknown", "schema", "cluster"])
def test_loader_rejects_broken_knowledge(monkeypatch, tmp_path, edit):
    data = raw_knowledge()
    edit(data)
    path = tmp_path / "k.json"
    path.write_text(json.dumps(data), encoding="utf-8")
    monkeypatch.setattr(engine, "KNOWLEDGE_PATH", path)
    with pytest.raises(ValueError):
        engine.load_control_knowledge_v2()


def test_evaluation_order_is_step_then_id_even_if_file_is_shuffled(monkeypatch):
    expected = [rid(n) for n in range(1, 27)]
    assert [e["rule_id"] for e in interpret(make_summary())["evaluations"]] == expected
    data = raw_knowledge()
    data["rules"].reverse()
    monkeypatch.setattr(engine, "load_control_knowledge_v2", lambda: data)
    assert [e["rule_id"] for e in interpret(make_summary())["evaluations"]] == expected


# ── 1단계 ─────────────────────────────────────────────────

@pytest.mark.parametrize("adj_d,cdi,expected", [
    ("0", 3, 1), ("0", 4, 2), ("0", 5, 2), ("0", 0, 1),
    ("+1", 3, 3), ("+1", 4, 3), ("+2", 5, 3), ("-1", 3, 4), ("-1", 4, 4), ("-2", 3, 5), ("-3", 5, 5),
])
def test_step1_initial_hypothesis(adj_d, cdi, expected):
    s = make_summary(adj_d=adj_d, cdi=cdi)
    assert matched(s) & set(range(1, 6)) == {expected}
    assert interpret(s)["initial_hypothesis"]["rule_id"] == rid(expected)


@pytest.mark.parametrize("cdi", [6, -1, 2.5, True, None, "x"])
def test_invalid_cdi_gives_no_initial_hypothesis_when_adj_d_is_zero(cdi):
    s = set_path(make_summary(), "specialIndices.CDI.score", cdi)
    assert interpret(s)["initial_hypothesis"] is None
    assert "specialIndices.CDI.score" in build(s)["unavailable_paths"]


# ── 3단계 경계값 ───────────────────────────────────────────

@pytest.mark.parametrize("ea,lam", list(itertools.product(
    [3.5, 4, 5, 5.5, 6, 6.5, 7, 11, 11.5], [0.5, 0.98, 0.99, 1.0, 1.2, 1.3])))
def test_step3_ea_lambda_boundaries(ea, lam):
    s = make_summary(adj_d="-1", left=2, right=ea - 2, lam=lam)
    if ea < 4:
        expected = {15} if lam >= 1 else ({13} if lam < 0.99 else set())
    else:
        expected = {12} if lam < 1 or ea > 6 else set()
    assert matched(s) & set(range(12, 18)) == expected

    context = build(s)
    status = "abandoned" if expected == {15} else "supported" if expected == {12} else "reassess"
    assert context["hypothesis_status"] == status
    assert (context["active_hypothesis"] is not None) == (status == "supported")
    assert (context["qualified_hypothesis"] is not None) == (expected == {13})
    assert context["stopped"] == (status == "abandoned")


@pytest.mark.parametrize("right,discarded", [(3, False), (3.5, False), (4, True)])
def test_wsumc_boundary_with_zero_m(right, discarded):
    s = make_summary(left=0, right=right)
    assert (16 in matched(s)) == discarded
    assert build(s)["hypothesis_status"] == ("discarded" if discarded else "reassess")


@pytest.mark.parametrize("left,discarded", [(2, False), (3, False), (4, True)])
def test_m_boundary_with_zero_wsumc(left, discarded):
    s = make_summary(left=left, right=0)
    assert (17 in matched(s)) == discarded
    assert build(s)["hypothesis_status"] == ("discarded" if discarded else "reassess")


@pytest.mark.parametrize("left,right", [(0, 3.5), (0, 0.5), (3, 0), (1, 0), (0, 0)])
def test_one_sided_zero_eb_limits_reliability(left, right):
    context = build(make_summary(left=left, right=right))
    assert context["hypothesis_status"] == "reassess"
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None
    assert any("0이므로" in text for text in context["limitations"])


def test_nonzero_eb_has_no_zero_limitation():
    assert not any("0이므로" in t for t in build(make_summary())["limitations"])


# ── 5단계 경계값 ───────────────────────────────────────────

@pytest.mark.parametrize("change,rule,hit", [
    ({"fm": 1}, 23, True), ({"fm": 2}, 23, False), ({"fm": 5}, 22, False), ({"fm": 6}, 22, True),
    ({"sum_c": 2}, 24, False), ({"sum_c": 3}, 24, True), ({"sum_v": 0}, 25, False), ({"sum_v": 1}, 25, True),
    ({"sum_t": 1}, 26, False), ({"sum_t": 2}, 26, True),
    ({"es": 3, "eb_left": 1, "eb_right": 2}, 21, False), ({"es": 4, "eb_left": 1, "eb_right": 3}, 21, True),
    ({"es": 4, "eb_left": 2, "eb_right": 2}, 21, False),
])
def test_step5_boundaries(change, rule, hit):
    assert matched(make_summary(**change)) & set(range(21, 27)) == ({rule} if hit else set())


# ── 단계 전이·중단 ─────────────────────────────────────────

def test_supported_keeps_initial_hypothesis_with_limitations_and_evidence():
    context = build(make_summary(adj_d="+1"))
    active = context["active_hypothesis"]
    assert active["rule_id"] == rid(3) and active["limitations"]
    assert active["evidence"] == {"core.Adj D": "+1"}


def test_revised_drops_active_hypothesis(monkeypatch):
    """현재 revise 규칙은 모두 연령 의존이라 도달할 수 없다. 전이 코드는 규칙을 바꿔 확인한다."""
    def edit(rules):
        rules[19].update(requires_age=False, automatic_application=True,
                         conditions={"path": "core.Adj es", "operator": "ge", "value": 5})
    patch_rules(monkeypatch, edit)
    context = build(make_summary())
    assert context["hypothesis_status"] == "revised"
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None


STOPS = [
    (dict(left=2, right=1.5, lam=1.0), 15, "abandoned"),
    (dict(left=0, right=4), 16, "discarded"),
    (dict(left=4, right=0), 17, "discarded"),
]


@pytest.mark.parametrize("kwargs,rule,status", STOPS)
def test_stop_blocks_later_steps_and_earlier_findings(kwargs, rule, status):
    s = make_summary(adj_d="-3", fm=6, sum_c=5, sum_v=2, sum_t=3, eb_right=9, es=14, **kwargs)
    result = interpret(s)
    assert max(e["step"] for e in result["evaluations"]) == 3 and result["stopped_at_step"] == 3
    context = build(s)
    assert context["hypothesis_status"] == status and context["stopped"] is True
    assert ids(context["findings"]) == {rule}
    assert context["independent_findings"] == []
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None
    # 폐기된 초기 가설 문장과 근거가 어디에도 남지 않는다.
    text = json.dumps(context, ensure_ascii=False)
    initial = result["initial_hypothesis"]
    assert initial["rule_id"] == rid(5)
    assert initial["interpretation"] not in text and rid(5) not in text
    assert "core.Adj D" not in context["required_evidence"]


@pytest.mark.parametrize("actions,status", [
    (("abandon", "discard"), "discarded"), (("abandon", "abandon"), "abandoned"),
])
def test_multiple_stop_conditions(monkeypatch, actions, status):
    """EA=EB 합이면 실제 규칙 15~17은 동시에 충족될 수 없으므로 조건을 바꿔 확인한다."""
    def edit(rules):
        for n, action in zip((15, 16), actions):
            rules[n].update(action=action, conditions={"path": "core.R", "operator": "gt", "value": 0})
    patch_rules(monkeypatch, edit)
    context = build(make_summary(fm=6))
    assert context["hypothesis_status"] == status
    assert ids(context["findings"]) == {15, 16}
    assert "Multiple stopping conditions matched." in context["limitations"]
    assert context["active_hypothesis"] is None


def test_real_stop_rules_are_mutually_exclusive_for_consistent_input():
    for left, half, lam in itertools.product(range(0, 9), range(0, 17), (0.5, 0.99, 1.0, 1.3)):
        assert len(matched(make_summary(left=left, right=half / 2, lam=lam)) & STOP_RULES) <= 1


def test_conflicting_initial_hypotheses_leave_no_hypothesis(monkeypatch):
    patch_rules(monkeypatch, lambda rules: rules[3].update(conditions=rules[1]["conditions"]))
    result = interpret(make_summary())
    assert result["initial_hypothesis"] is None and "Conflicting initial hypotheses" in result["limitations"]


# ── 제한된 가설·독립 소견 ──────────────────────────────────

@pytest.mark.parametrize("adj_d,rule", [("0", 1), ("+1", 3), ("-1", 4), ("-3", 5)])
def test_qualified_hypothesis_carries_limitations(adj_d, rule):
    context = build(make_summary(adj_d=adj_d, left=2, right=1.5))
    q = context["qualified_hypothesis"]
    assert q["rule_id"] == rid(rule) and q["scope"] == "conditional_hypothesis"
    original = next(r for r in raw_knowledge()["rules"] if r["rule_id"] == rid(rule))
    assert set(original["limitations"]) < set(q["limitations"])
    assert context["active_hypothesis"] is None
    assert q["evidence"].items() <= context["required_evidence"].items()


def test_no_qualified_hypothesis_without_initial_hypothesis():
    context = build(make_summary(adj_d="-", left=2, right=1.5))
    assert 13 in ids(context["findings"]) and context["qualified_hypothesis"] is None


def test_independent_findings_are_separated_when_stop_conditions_unresolved():
    s = set_path(make_summary(left=2, right=1.5, fm=6, sum_v=1), "core.L", "-")
    context = build(s)
    assert context["hypothesis_status"] == "undetermined"
    assert context["findings"] == [] and context["active_hypothesis"] is None
    assert ids(context["independent_findings"]) == {22, 25}
    assert all(f["scope"] == "indicator_only" for f in context["independent_findings"])
    assert context["required_evidence"] == {"core.FM": 6, "core.SumV": 1}


# ── EA/EB 불일치 ──────────────────────────────────────────

@pytest.mark.parametrize("lam,status,field", [
    (0.5, "reassess", "findings"),  # L<1이면 EA 없이도 중단 조건(EA<4, L>=1)이 거짓으로 확정된다
    (1.2, "undetermined", "independent_findings"),
])
def test_ea_eb_mismatch_disables_ea(lam, status, field):
    s = make_summary(left=3, right=3, ea="9", fm=6, lam=lam)
    before = copy.deepcopy(s)
    context = build(s)
    assert context["consistency_issues"][0]["code"] == "EA_EB_MISMATCH"
    assert context["hypothesis_status"] == status
    assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None
    assert "core.EA" in context["unavailable_paths"] and "core.EA" not in context["observed_evidence"]
    assert ids(context[field]) == {22}
    assert s == before


@pytest.mark.parametrize("ea,left,right", [("6.5", "3", "3.5"), (6.5, 3, 3.5), ("6.50", "3.0", "3.5")])
def test_equivalent_number_formats_are_not_a_mismatch(ea, left, right):
    s = make_summary()
    for path, value in (("core.EA", ea), ("core.EB.left", left), ("core.EB.right", right)):
        set_path(s, path, value)
    assert build(s)["consistency_issues"] == [] and build(s)["hypothesis_status"] == "supported"


def test_mismatch_with_discard_has_no_recent_control():
    context = build(make_summary(left=0, right=6, ea="9"))
    assert context["hypothesis_status"] == "discarded" and context["recent_control"] is None


# ── 잘못된 값 ─────────────────────────────────────────────

BAD = [None, -1, "-1", True, False, "", "-", "N/A", "abc", math.nan, math.inf, -math.inf, "NaN", "Infinity",
       [], [3], {}, {"value": 3}]
NONNEGATIVE = sorted(OBSERVED - {"core.Adj D", "core.D"})


@pytest.mark.parametrize("path", NONNEGATIVE)
@pytest.mark.parametrize("bad", BAD, ids=repr)
def test_invalid_values_never_become_evidence(path, bad):
    s = set_path(make_summary(fm=6, sum_v=1), path, bad)
    context = build(s)
    assert path in context["unavailable_paths"]
    assert path not in context["observed_evidence"] and path not in context["required_evidence"]
    json.dumps(context, allow_nan=False)


@pytest.mark.parametrize("path", ["core.Adj D", "core.D"])
@pytest.mark.parametrize("bad", [b for b in BAD if b not in (-1, "-1") or b is True] + [0.5, "0.5"], ids=repr)
def test_invalid_d_values(path, bad):
    context = build(set_path(make_summary(), path, bad))
    assert path in context["unavailable_paths"]
    if path == "core.Adj D":
        assert context["active_hypothesis"] is None and context["qualified_hypothesis"] is None


@pytest.mark.parametrize("summary", [{}, {"core": None}, {"core": []}, {"core": {"EB": "3:3.5"}}])
def test_malformed_summary_is_undetermined(summary):
    context = build(summary)
    assert context["hypothesis_status"] == "undetermined" and context["required_evidence"] == {}


@pytest.mark.parametrize("path,values", [
    ("core.L", [0.5, "0.5", "0.50"]), ("core.FM", [6, "6", 6.0]), ("core.EA", ["6.5", 6.5]),
    ("core.es", [8, "8"]), ("core.D", ["0", 0, "+0"]),
])
def test_number_and_numeric_string_give_same_result(path, values):
    outcomes = []
    for value in values:
        context = build(set_path(make_summary(fm=6), path, value))
        outcomes.append((context["hypothesis_status"], ids(context["findings"]), context["unavailable_paths"]))
    assert all(o == outcomes[0] for o in outcomes)


@pytest.mark.parametrize("path,value", [("core.Adj D", 0), ("core.Adj D", -1), ("specialIndices.CDI.score", "2")])
def test_value_accepted_as_available_is_also_used_by_step1(path, value):
    """사용 가능 근거로 인정한 값이면 1단계 규칙도 같은 값을 판정할 수 있어야 한다."""
    context = build(set_path(make_summary(), path, value))
    assert path in context["observed_evidence"]
    assert context["active_hypothesis"] is not None


def test_comparison_primitives():
    assert to_number(True) is None and to_number("1e999999999") != 0
    assert to_number(" 3.50 ") == to_number(3.5)
    assert compare_values("10", "gt", 9) is True and compare_values("abc", "gt", 9) is None
    assert compare_values(True, "eq", 1) is None
    assert combine_results("and", [None, False]) is False and combine_results("and", [None, True]) is None
    assert combine_results("or", [None, True]) is True and combine_results("or", [None, False]) is None
    with pytest.raises(ValueError):
        compare_values(1, "between", 2)
    with pytest.raises(ValueError):
        evaluate_condition_v2({"operator": "and", "items": []}, {})


# ── 연령·개인력·규준 ──────────────────────────────────────

def test_injected_age_and_normative_values_change_nothing():
    s = make_summary(left=2, right=3, lam=1.2)
    t = copy.deepcopy(s)
    t.update(age=35, history="상실", normative={"EA_status": "average", "Adj_es_status": "average", "age_group": "adult"},
             assessment={"EA_reliable": True})
    assert build(s) == build(t)
    skipped = {int(e["rule_id"][-3:]) for e in interpret(t)["evaluations"] if e["status"] == "skipped"}
    assert skipped == AGE_RULES


@pytest.mark.parametrize("name,values", [("r", [16, 17]), ("adj_es", [4, 5, 9, 10])])
def test_indicators_without_active_rules_do_not_change_interpretation(name, values):
    """R과 Adj es에는 연령과 무관한 규칙이 없다(현재 동작 기록)."""
    results = [build(make_summary(**{name: v})) for v in values]
    assert len({(r["hypothesis_status"], tuple(sorted(ids(r["findings"]))), tuple(r["limitations"]))
                for r in results}) == 1


def test_v_and_t_do_not_recalculate_scores():
    s = make_summary(sum_v=2, sum_t=3, adj_d="-1", d="-2")
    evidence = build(s)["observed_evidence"]
    assert (evidence["core.Adj D"], evidence["core.D"], evidence["core.Adj es"], evidence["core.SumT"]) == ("-1", "-2", 7, 3)


# ── 최근 통제능력(D) ───────────────────────────────────────

@pytest.mark.parametrize("eb,lam,expected", [
    ((0, 5), 0.99, False), ((0, 5.5), 0.99, True), ((0, 5.5), 1.0, False), ((0, 4), 0.5, False),
    ((5, 0), 0.5, False), ((6, 0), 0.99, True), ((6, 0), 1.2, False), ((3, 3), 0.5, False), ((2, 1.5), 1.3, False),
])
def test_recent_control_conditions(eb, lam, expected):
    context = build(make_summary(left=eb[0], right=eb[1], lam=lam, d="-1"))
    assert (context["recent_control"] is not None) == expected
    assert ("core.D" in context["required_evidence"]) == expected


@pytest.mark.parametrize("d", ["-1", "0", "+1"])
def test_recent_control_wording(d):
    recent = build(make_summary(left=0, right=6, d=d))["recent_control"]
    assert ("과부하" in recent["interpretation"]) == (d == "-1")
    if d != "-1":
        assert "확정하지 않는다" in recent["interpretation"]
    assert any("복원하지 않는다" in x for x in recent["limitations"])


def test_recent_control_requires_valid_d():
    assert build(make_summary(left=0, right=6, d="-"))["recent_control"] is None


# ── 전체 조합 불변식 ───────────────────────────────────────

def test_invariants_over_grid():
    allowed = {"supported", "reassess", "discarded", "abandoned", "undetermined"}
    for adj_d, cdi, (left, right), lam, fm in itertools.product(
            ("-3", "0", "+1", "-"), (3, 4), ((0, 3), (0, 5.5), (2, 1.5), (2, 3), (4, 0), (4, 5)),
            (0.5, 0.99, 1.0, 1.3, "-"), (1, 6)):
        s = make_summary(adj_d=adj_d, cdi=cdi, left=left, right=right, lam=lam, fm=fm, d="-1")
        before = copy.deepcopy(s)
        c = build(s)
        assert s == before
        assert c["hypothesis_status"] in allowed
        assert c["required_evidence"].items() <= c["observed_evidence"].items()
        assert set(c["observed_evidence"]) | set(c["unavailable_paths"]) == OBSERVED
        assert not set(c["observed_evidence"]) & set(c["unavailable_paths"])
        assert (c["active_hypothesis"] is not None) == (c["hypothesis_status"] == "supported")
        assert not (c["findings"] and c["independent_findings"])
        assert not (ids(c["findings"]) & AGE_RULES)
        assert c["recent_control"] is None or c["hypothesis_status"] == "discarded"
        assert c["clinical_review_status"] == "pending"
