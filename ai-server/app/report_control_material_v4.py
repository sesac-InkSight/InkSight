"""해석 자료 4차(control_material="refined4"). refined3의 결과를 받아 해석을 채우고 역할별로 나눈다.

해석: 회피적 반응유형, 최근의 상황적 스트레스를 더하고, 감정 압도·억제와 Adj D=-1의 빠진 뜻을 채운다.
제한: Adj es와 EA는 연령에 따라 답이 갈리는 쪽만 유보하고, 양수인 Adj D의 과대추정 가능성을 밝힌다.
역할: 본문 근거(required_evidence)와 내부 판단용 근거(internal_evidence)를 나눈다.
엔진의 판정(hypothesis_status)과 점수 값은 바꾸지 않는다. 문구, 조건, 쪽수는 control_material_v4.json에 있다.
"""
import json
from copy import deepcopy

from app.interpretation_rules_v2 import get_indicator_value, is_valid_control_value, to_number
from app.report_control_material import age_independent_position
from app.report_control_material_v2 import FEW_RESPONSES, load_control_material_v2, low_for_some_ages
from app.report_control_material_v3 import MATERIAL_PATH as V3_PATH, refine_control_context_v3
from app.report_interpretation_v2 import load_control_knowledge_v2, prepare_control_summary

MATERIAL_PATH = V3_PATH.with_name("control_material_v4.json")
MIN_RESPONSES = 14          # 워크북 22쪽. 이보다 짧은 기록에는 새 소견을 붙이지 않는다
MIN_ES_GAP = 2              # 77쪽 결과 1
HYPOTHESES = ("active_hypothesis", "qualified_hypothesis")


def load_control_material_v4():
    data = json.loads(MATERIAL_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control material")
    return data


def has_avoidant_style(value_of):
    """52~53쪽. value_of(경로)는 유효한 숫자 또는 None을 돌려준다."""
    left, right, ea, lam, responses = map(
        value_of, ("core.EB.left", "core.EB.right", "core.EA", "core.L", "core.R"))
    if None in (left, right, ea, lam, responses):
        return False
    short_and_borderline = ea == 4 and responses < FEW_RESPONSES
    return (left > 0 and right > 0 and ea >= 4 and lam >= 1
            and responses >= MIN_RESPONSES and not short_and_borderline)


def refine_control_context_v4(context, summary):
    """prepare_report_context_v16의 결과를 받아 새 자료를 돌려준다. 입력은 바꾸지 않는다."""
    material = load_control_material_v4()
    reference = load_control_knowledge_v2()["normative_reference"]
    refined = deepcopy(refine_control_context_v3(context, summary))
    prepared, _ = prepare_control_summary(summary)
    decided_with = dict(refined["required_evidence"])     # refined3이 본문에 요구하던 값. 아래에서 역할을 나눈다
    writer_only = list(refined.get("writer_only", {}).get("rules", []))

    def raw(path):
        value = get_indicator_value(prepared, path)
        return value if is_valid_control_value(path, value) else None

    def number(path):
        return to_number(raw(path))

    def note(*paths):
        decided_with.update({p: raw(p) for p in paths if raw(p) is not None})

    _complete_interpretations(refined, material, writer_only)
    recent = refined["recent_control"]
    if recent and recent["interpretation"] == material["recent_control_note"]["text"]:
        # 소견이 아니라 작성자가 지킬 점이므로 본문용 자리에서 옮긴다
        writer_only.append(material["recent_control_note"]["writer_only"])
        decided_with.update(recent["evidence"])
        refined["recent_control"] = None
    avoidant = not refined["stopped"] and has_avoidant_style(number)
    if avoidant:
        entry = material["avoidant_style"]
        note("core.L", "core.EA", "core.EB.left", "core.EB.right", "core.R")
        refined["findings"].append(_finding(entry, entry["interpretation"]))
        writer_only += entry["writer_only"]
        for finding in (*refined["findings"], *refined["independent_findings"]):
            if finding["rule_id"] == material["needs_with_avoidant_style"]["rule_id"]:
                finding["interpretation"] = material["needs_with_avoidant_style"]["interpretation"]

    if refined["hypothesis_status"] == "supported":
        _add_situational_stress(refined, material["situational_stress"], number, note, writer_only)
    refined["findings"].sort(key=lambda f: f["step"])

    _rewrite_limits(refined, material, reference, number, note, writer_only)
    _split_evidence(refined, material, decided_with, raw)

    hidden = material["dropped_procedure"]["writer_only_about_hidden_values"]
    rules = [rule for rule in dict.fromkeys(writer_only) if rule != hidden]
    refined.pop("writer_only", None)
    if rules:
        refined["writer_only"] = {"note": load_control_material_v2()["writer_only_note"], "rules": rules}
    return refined


def _finding(entry, interpretation):
    return {"rule_id": entry["rule_id"], "step": entry["step"], "action": "supplement",
            "interpretation": interpretation, "limitations": [], "evidence": {}}


def _complete_interpretations(refined, material, writer_only):
    """교재에 있는데 빠져 있던 뜻을 채운다. 신뢰성이 낮은 가설은 문장이 달라 바뀌지 않는다."""
    items = [*refined["findings"], *(refined[k] for k in HYPOTHESES if refined[k])]
    for item in items:
        entry = material["replaced_interpretations"].get(item["rule_id"])
        if entry and entry["from"] in item["interpretation"]:
            item["interpretation"] = item["interpretation"].replace(entry["from"], entry["to"])
            if "writer_only" in entry:
                writer_only.append(entry["writer_only"])
        if item["rule_id"] == "CONTROL_015":
            # R이 17 이상이면 결론을 바꾸지 않는 확인 절차이므로 본문에 쓰지 않는다
            item["interpretation"] = item["interpretation"].replace(
                " " + material["dropped_procedure"]["enough_responses"], "")


def _add_situational_stress(refined, entry, number, note, writer_only):
    """3장. D<Adj D이고 es와 Adj es의 차이가 2 이상일 때만 최근의 부담을 말한다."""
    paths = ("core.D", "core.Adj D", "core.es", "core.Adj es")
    d, adj_d, es, adj_es = map(number, paths)
    if None in (d, adj_d, es, adj_es) or d >= adj_d or es - adj_es < MIN_ES_GAP:
        return
    note(*paths)
    # 차이가 커도 D가 0 이상이면 80쪽과 85쪽의 정도가 달라 정도를 말하지 않는다
    sentences = [entry["marked_load" if adj_d - d >= 2 and d < 0 else "load"]]
    if d == -1:
        sentences.append(entry["d_minus_one"])
    elif d < -1 and adj_d >= -1:          # Adj D가 -2 이하이면 가설이 이미 같은 위험을 말한다
        sentences.append(entry["d_below_minus_one"])
    refined["findings"].append(_finding(entry, " ".join(sentences)))
    writer_only += entry["writer_only"]
    if d >= 0:
        writer_only.append(entry["writer_only_d_not_negative"])
    for finding in refined["findings"]:
        finding["limitations"] = [entry["distress_to"] if x == entry["distress_from"] else x
                                  for x in finding["limitations"]]


def _rewrite_limits(refined, material, reference, number, note, writer_only):
    """문장마다 근거를 붙이고, 연령에 따라 답이 갈리는 물음만 한 문장으로 묶어 유보한다."""
    status = refined["hypothesis_status"]
    adj, level, control = material["adj_es"], material["resource_level"], material["control_level_limit"]
    adj_d, adj_es, ea = number("core.Adj D"), number("core.Adj es"), number("core.EA")
    old = refined["limitations"]
    limits, questions, asked = [], [], {}
    both_sides = all((number(p) or 0) > 0 for p in ("core.EB.left", "core.EB.right"))
    evaluated = (status in ("supported", "reassess") and not refined["stopped"] and both_sides
                 and None not in (ea, number("core.L")))

    # 1. 양수인 Adj D는 자원이 평균을 넘을 때만 그대로 믿는다(50, 51, 54, 56쪽)
    low_demand = (evaluated and adj_d is not None and adj_d > 0 and adj_es is not None
                  and 4 <= ea <= reference["EA"]["child_10_or_younger"][1])
    if low_demand:
        note("core.Adj es")
        limits.append({"text": material["low_demand_limit"][status], "paths": ["core.Adj D", "core.Adj es"]})
        # 이 제한이 높게 평가되었을 가능성을 말하므로 반대되는 작성자용 규칙은 뺀다
        writer_only[:] = [x for x in writer_only if x != material["underestimate_rule"]]

    missing = material["adj_d_missing"]
    reliability = [f for f in refined["findings"] if f["rule_id"] == "CONTROL_012"]
    refined["findings"] = [f for f in refined["findings"] if f["rule_id"] != "CONTROL_012"]
    if reliability or any(x in missing["from"] for x in old):
        # 신뢰성 판정(012)은 소견이 아니다. CDI처럼 통제능력 판단에 필요한 값이 없을 때만 여기까지 남는다
        # 규칙 엔진의 내부 문장 대신 내담자에 관한 제한으로 쓴다
        old = [x for x in old if x not in missing["from"]]
        limits.append({"text": missing["text"], "paths": []} if adj_d is None
                      else {"text": missing["other_values"], "paths": None})

    for text in old:
        if text == control["from"]:
            if not (low_demand and status == "reassess"):
                limits.append({"text": control["text"], "paths": ["core.Adj D"]})
        elif text == adj["above"]:
            limits.append({"text": text, "paths": ["core.Adj es"]})
        elif text not in (adj["from"], level["from"]):
            limits.append({"text": text, "paths": None})

    # 2. 자원의 수준: EA를 믿을 수 있어도 많고 적음은 연령에 따라 갈린다(50~52쪽)
    if evaluated and age_independent_position("EA", ea, reference) is None:
        high_lambda_reassess = status == "reassess" and (number("core.L") or 0) >= 1
        if low_for_some_ages(ea, reference) and (high_lambda_reassess or (adj_d is not None and adj_d >= 0)):
            questions.append(level["low_question"])
        elif ea > reference["EA"]["child_10_or_younger"][1] and adj_d is not None and adj_d > 0:
            questions.append(level["high_question"])
        if questions:
            asked["core.EA"] = True
            writer_only.append(level["writer_only"])

    # 3. 내적 요구: 5 미만은 어느 연령에서도 많지 않고, 5 이상은 어느 연령에서도 적지 않다(57쪽)
    below_adult = adj_es is not None and adj_es < reference["Adj es"]["general_expected_range"][0]
    depends_on_low = (status == "supported" and adj_d is not None and adj_d >= 0 and below_adult)
    if not low_demand and (adj["from"] in old or depends_on_low):
        note("core.Adj es")
        asked["core.Adj es"] = True
        if below_adult:
            limits.append({"text": adj["not_high"], "paths": ["core.Adj es"]})
        questions.append(adj["low_question" if below_adult else "high_question"])

    if questions:
        age = material["age_limit"]
        limits.append({"text": age["template"].format(questions=age["joiner"].join(questions)), "paths": list(asked)})
    refined["limitations"] = limits


def _split_evidence(refined, material, decided_with, raw):
    """본문에 적을 근거와 내부 판단에만 쓴 근거를 나눈다. 값은 요약표 그대로다."""
    body, known = {}, True

    def pick(paths):
        chosen = {p: raw(p) for p in paths if raw(p) is not None}
        body.update(chosen)
        return chosen

    items = [*(refined[k] for k in HYPOTHESES if refined[k]), *refined["findings"], *refined["independent_findings"]]
    for item in items:
        paths = material["body_evidence"].get(item["rule_id"])
        if paths is None:
            paths = list(item["evidence"])
        elif item["rule_id"] == "CONTROL_015" and "(R)" in item["interpretation"]:
            paths = [*paths, "core.R"]         # 반응 수가 적다는 말이 본문에 있을 때만
        decided_with.update(item["evidence"])
        item["evidence"] = pick(paths)
    if refined["recent_control"]:
        decided_with.update(refined["recent_control"]["evidence"])
        refined["recent_control"]["evidence"] = pick(material["body_evidence"]["recent_control"])

    for limit in refined["limitations"]:
        paths = limit.pop("paths")
        known = known and paths is not None
        limit["evidence"] = pick(paths or [])
    if not known or not body:
        # 역할을 정하지 않은 제한(결측, 값 불일치)이 있으면 기존처럼 모두 본문 근거로 둔다
        body.update(decided_with)

    refined["required_evidence"] = body
    refined["internal_evidence"] = {p: v for p, v in decided_with.items() if p not in body}


def writing_view(refined):
    """LLM에 줄 자료. 규칙 번호, 단계, 빈 칸, 내부 판단용 지표는 넣지 않는다."""
    def item(source):
        view = {"interpretation": source["interpretation"], "evidence": source["evidence"], "required_in_report": True}
        if source["limitations"]:
            view["limitations"] = source["limitations"]
        return view

    view = {"hypothesis_status": refined["hypothesis_status"]}
    for key in (*HYPOTHESES, "recent_control"):
        if refined[key]:
            view[key] = item(refined[key])
    for key in ("findings", "independent_findings"):
        if refined[key]:
            view[key] = [item(f) for f in refined[key]]
    if refined["limitations"]:
        view["limitations"] = refined["limitations"]
    view["required_evidence"] = refined["required_evidence"]
    if "writer_only" in refined:
        view["writer_only"] = refined["writer_only"]
    return view
