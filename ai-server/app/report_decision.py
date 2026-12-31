"""통제와 스트레스 내성의 규칙 기반 판정."""
from app.interpretation_rules_v2 import get_indicator_value, is_valid_control_value, to_number
from app.report_interpretation_v2 import build_control_report_context_v2, load_control_knowledge_v2
from app.report_control_material import age_independent_position
from app.report_control_material_v2 import low_for_some_ages, FEW_RESPONSES
from app.report_control_material_v4 import has_avoidant_style, MIN_ES_GAP
from app.report_narrative import _observed, d_score, EGO_CUTOFF
from app import report_relations as rel


def revisions(number, recent):
    """입문 59~60, 82~84쪽. 계산 결과는 생활사 확인과 별도로 보관한다."""
    ea, base, adj, t, v, cdi, ego = map(number, (
        "EA", "Adj es", "Adj D", "SumT", "SumV", "CDI", "Egocentricity"))
    if None in (ea, base, adj) or d_score(ea - base) != adj:
        return {}, None, None
    shifts = {}
    if t is not None and t > 1:
        shifts["loss"] = t - 1
    if v is not None and v > 0:
        shifts["guilt"] = v
    if len(shifts) == 2:
        shifts["both"] = sum(shifts.values())
    scores = {key: d_score(ea - base + shift) for key, shift in shifts.items()}
    # 현재 차이의 재검토에는 연령별 자기중심성 기준이 필요하다.
    # 15세 미만의 규준을 자동 적용하지 않는다.
    eligible = dict(scores)
    if recent and (ego is None or ego < EGO_CUTOFF):
        for key in ("guilt", "both"):
            eligible.pop(key, None)
    def band(value):
        return max(-2, min(1, value))
    changed = {k: s for k, s in eligible.items() if band(s) != band(adj)}
    if not changed:
        return scores, None, None
    kind = ("either" if {"loss", "guilt"} <= changed.keys() else
            next(k for k in ("loss", "guilt", "both") if k in changed))
    similar = adj < 0 and all(s == 0 for s in changed.values()) and cdi is not None and cdi < 4
    return scores, kind, "similar" if similar else "better"


def decide(summary):
    context = build_control_report_context_v2(summary)
    raw, n = _observed(summary)
    status = context["hypothesis_status"]
    findings = {f["rule_id"].removeprefix("CONTROL_") for f in context["findings"]}
    facts = set()
    ea, adj, aes, d, r = map(n, ("EA", "Adj D", "Adj es", "D", "R"))
    es = to_number(get_indicator_value(summary, "core.es"))
    refs = load_control_knowledge_v2()["normative_reference"]
    observed = dict(context["observed_evidence"])
    def unseen():
        """값이 없거나 올바르지 않아 판단하지 못한 지표. 이 요약표의 해석에 실제로 쓰이는 것만 고른다."""
        names = ["SumT", "SumV", "CDI", "Egocentricity"]
        if not context["stopped"]:
            names += ["FM", "SumC'"]
            if "any_recent" in facts:
                names += ["m", "SumY"]
            if "030" in facts and d is not None and d < 0:
                names += ["Pure C", "M-", "Mnone"]
        if n("L") is not None and n("L") >= 1:
            names.append("R")
        absent = [k for k in names if n(k) is None]
        if not context["stopped"] and not {"core.eb.left", "core.eb.right"} <= observed.keys():
            absent.append("eb")
        return absent
    def result(scores=None, outcome=None):
        return dict(status=status, stopped=context["stopped"], facts=sorted(facts),
                    observed=observed, missing=unseen(), revisions=scores or {}, outcome=outcome)
    if n("SumV") is not None and n("SumV") > 0:
        facts.add("SumV>0")
    for name in ("S-CON", "DEPI"):
        if get_indicator_value(summary, f"specialIndices.{name}.positive") is True:
            facts.add(name.lower().replace("-", "") + "_positive")
    if context["consistency_issues"]:
        raise rel.SummaryInputError(" ".join(issue["message"] for issue in context["consistency_issues"]))
    for score, demand, value, demand_value in (("D", "es", d, es), ("Adj D", "Adj es", adj, aes)):
        if None not in (ea, demand_value, value) and d_score(ea - demand_value) != value:
            raise rel.SummaryInputError(f"{score}가 EA와 {demand}로 계산한 점수와 일치하지 않습니다.")

    required = ["core.EA", "core.EB.left", "core.EB.right"]
    if not context["stopped"]:
        required += ["core.D", "core.Adj D", "core.es", "core.Adj es", "specialIndices.CDI.score"]
    if not context["stopped"] or "015" in findings:
        required.append("core.L")
    reasons = []
    for path in required:
        value = get_indicator_value(summary, path)
        if is_valid_control_value(path, value):
            continue
        if path == "core.L" and value == "-":
            pure_f = to_number(get_indicator_value(summary, "determinants.single.F"))
            if r is not None and pure_f is not None and r != pure_f:
                reasons.append("Lambda의 계산 불가 표기(-)가 R과 F 반응 수에 일치하지 않습니다.")
            else:
                reasons.append("Lambda가 계산 불가(-)로 표시되어 현재 G 규칙으로 통제력을 판정할 수 없습니다.")
        elif value is None:
            reasons.append(f"{rel.label(path)} 누락")
        else:
            reasons.append(f"{rel.label(path)} 값 확인 필요")
    if reasons:
        raise rel.SummaryInputError(", ".join(reasons))
    if context["stopped"]:
        if "015" in findings:
            facts.update(("015", "L:STOPPED"))
            if r is not None:
                facts.add("few_responses" if r < FEW_RESPONSES else "R>=17")
        elif findings & {"016", "017"}:
            facts.update(findings & {"016", "017"})
            facts.add("replacement")
            if context["recent_control"] and d is not None and d < 0:
                facts.add("RECENT")
        else:
            raise rel.PlanError("지원하지 않는 중단 조건")
        return result()
    if status == "undetermined":
        raise rel.SummaryInputError("현재 G 규칙으로 이 요약표의 타당성 또는 중단 조건을 판정할 수 없습니다.")
    if status not in ("supported", "reassess"):
        raise rel.PlanError("지원하지 않는 G 해석 상태")
    parts = [n(k) for k in ("FM", "m", "SumC'", "SumT", "SumV", "SumY")]
    if None not in parts:
        fm, m, cp, t, v, y = parts
        left, right = fm + m, cp + t + v + y
        total = left + right
        checks = (
            ("eb 왼쪽", to_number(observed.get("core.eb.left")), left),
            ("eb 오른쪽", to_number(observed.get("core.eb.right")), right),
            ("es", es, total),
            ("Adj es", aes, total - max(m - 1, 0) - max(y - 1, 0)),
        )
        for name, value, expected in checks:
            if value is not None and value != expected:
                raise rel.SummaryInputError(f"{name} 값이 구성 지표(FM, m, SumC', SumT, SumV, SumY)로 계산한 값과 일치하지 않습니다.")
    strong = status == "supported" and context["active_hypothesis"] is not None
    hypothesis = context["active_hypothesis"] or context["qualified_hypothesis"]
    if hypothesis:
        facts.add(hypothesis["rule_id"][-3:])
    facts.update(findings & {"021", "022", "023", "024", "025", "026"})
    if strong:
        facts.add("strong")
        if facts & {"004", "005"}:
            facts.add("usual_difficulty")
    eb = [to_number(observed.get(p)) for p in ("core.EB.left", "core.EB.right")]
    if None in eb:
        raise rel.PlanError("EB 미확인")
    if 0 in eb:
        facts.add("L:EB_ZERO")
    if "013" in findings:
        facts.update(("011", "L:EA_LOW"))
        if adj >= 0:
            facts.add("L:RESOURCE_ADJ_D")
    if strong and age_independent_position("EA", ea, refs) == "above":
        facts.update(("028", "L:RESOURCE_USE"))
    if "003" in facts and "028" not in facts:
        facts.add("L:ADAPTATION")
        facts.discard("strong")
    if ea >= 7:
        facts.add("EA>=7")
    if ea <= 9:
        facts.add("EA<=9")
    if r is not None and r >= FEW_RESPONSES:
        facts.add("R>=17")
    if has_avoidant_style(lambda path: to_number(observed.get(path))):
        facts.add("029")
    if adj == 0:
        facts.add("Adj D=0")
    if adj > 0 and 4 <= ea <= refs["EA"]["child_10_or_younger"][1]:
        facts.add("L:LOW_DEMAND" if strong else "L:LOW_DEMAND_REASSESS")
    elif not hypothesis:
        facts.add("L:CONTROL_LEVEL")
    if low_for_some_ages(ea, refs) and (strong or adj >= 0 or (status == "reassess" and n("L") >= 1)):
        facts.update(("L:AGE", "ask_ea_low"))
    elif 9 < ea <= 11 and adj > 0:
        facts.update(("L:AGE", "ask_ea_high"))
    if age_independent_position("Adj es", aes, refs) == "above":
        facts.add("027" if findings & {"012", "013"} else "L:DEMAND_HIGH")
    elif not facts & {"L:LOW_DEMAND", "L:LOW_DEMAND_REASSESS"}:
        if aes < 5 and (adj >= 0 or not hypothesis):
            facts.update(("L:AGE", "ask_es_low", "L:DEMAND_NOT_HIGH"))
        elif not hypothesis:
            facts.update(("L:AGE", "ask_es_high"))
    facts.add("D>=0" if d >= 0 else "D=-1" if d == -1 else "D<=-2")
    if d < adj:
        facts.add("D<Adj D")
        if es - aes == 1:
            facts.add("one_point")
        if strong and es - aes >= MIN_ES_GAP:
            facts.add("030")
            if adj - d == 1:
                facts.add("gap=1")
            elif d < 0:
                facts.add("marked")
            for name, tag in (("Pure C", "pure_c"), ("M-", "m_minus"), ("Mnone", "m_none")):
                if d < 0 and n(name) is not None and n(name) > 0:
                    facts.add(tag)
    if "021" in facts and adj >= 0 and "030" not in facts:
        facts.add("L:DISTRESS")
    if "030" in facts and "025" in facts and n("Egocentricity") is not None and n("Egocentricity") >= EGO_CUTOFF:
        facts.add("guilt_recent")
    facts = rel._more_facts(facts, summary, raw, n)
    scores, kind, outcome = revisions(n, "030" in facts)
    if kind and "strong" in facts:
        facts.update(("alt", "alt:" + kind))
    else:
        outcome = None
    return result(scores, outcome)
