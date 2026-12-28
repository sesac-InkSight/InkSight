"""v16 해석 자료를 다듬는 후보. 엔진의 판정(hypothesis_status)과 점수 값은 바꾸지 않는다.

v16이 만든 자료를 받아 다음만 한다. 문구와 쪽수는 report_knowledge/control_material.json에 있다.
- EA의 신뢰성(CONTROL_013)과 자원량의 수준(CONTROL_011)을 나눈다.
- 모든 연령대에서 같은 판단이 나올 때만 규준 소견을 넣고, 갈리면 제한을 남긴다.
- 조건이 충족되지 않은 R 설명과 내부 절차 문장을 뺀다.
기본값은 꺼짐이다. generate_report_draft(control_material="refined")일 때만 쓴다.
"""
import json
from copy import deepcopy

from app.interpretation_rules_v2 import evaluate_condition_v2, is_valid_control_value, to_number
from app.report_interpretation_v2 import KNOWLEDGE_PATH, load_control_knowledge_v2

MATERIAL_PATH = KNOWLEDGE_PATH.with_name("control_material.json")
RELIABILITY_EVIDENCE = ("core.EA", "core.EB.left", "core.EB.right", "core.L")


def load_control_material():
    data = json.loads(MATERIAL_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control material")
    return data


def age_independent_position(indicator, value, reference):
    """모든 연령대에서 같은 쪽으로 벗어나면 below/above, 연령에 따라 갈리거나 범위 안이면 None."""
    number = to_number(value)
    if number is None:
        return None

    if indicator == "EA":
        bands = [band for band in reference["EA"].values()
                 if isinstance(band, list) and len(band) == 2 and all(isinstance(x, int) for x in band)]
        if number < min(low for low, _ in bands):
            return "below"
        return "above" if number > max(high for _, high in bands) else None

    if indicator == "Adj es":
        # 12세 이하는 "약간 낮다"고만 되어 있어 하한은 정할 수 없다. 상한은 성인 기준이 가장 높다.
        return "above" if number > reference["Adj es"]["general_expected_range"][1] else None

    raise ValueError(f"No norm for {indicator}")


def _without(items, removed):
    return [item for item in items if item not in removed]


def _finding(entry, evidence, extra_limitations=()):
    return {
        "rule_id": entry["rule_id"],
        "step": entry["step"],
        "action": "supplement",
        "interpretation": entry["interpretation"],
        "limitations": [*entry["limitations"], *extra_limitations],
        "evidence": evidence,
    }


def refine_control_context(context, summary):
    """prepare_report_context_v16의 결과를 받아 새 자료를 돌려준다. 입력은 바꾸지 않는다."""
    material = load_control_material()
    knowledge = load_control_knowledge_v2()
    reference = knowledge["normative_reference"]
    rules = {rule["rule_id"]: rule for rule in knowledge["rules"]}
    procedure = set(material["internal_procedure_sentences"])

    refined = deepcopy(context)
    required = refined["required_evidence"]
    status = refined["hypothesis_status"]

    # 1. 문구: 내부 절차 문장을 빼고, 교재보다 약해진 해석을 바로잡는다.
    for finding in (*refined["findings"], *refined["independent_findings"]):
        rewrite = material["rewritten_interpretations"].get(finding["rule_id"])
        if rewrite:
            finding["interpretation"] = rewrite["interpretation"]
            finding["limitations"] = [*rewrite["limitations"], *finding["limitations"]]
        finding["limitations"] = _without(finding["limitations"], procedure)

    # 2. 구조화된 환경에서의 기능은 Adj D 가설의 뒷부분이므로 가설과 같은 신뢰성 제한을 받는다.
    for key in ("active_hypothesis", "qualified_hypothesis"):
        hypothesis = refined[key]
        if hypothesis is None:
            continue
        hypothesis["limitations"] = _without(hypothesis["limitations"], procedure)
        structured = material["structured_environment"].get(hypothesis["rule_id"])
        if structured:
            hypothesis["interpretation"] += " " + structured["interpretation"]
            hypothesis["limitations"] = _without(hypothesis["limitations"], {structured["replaces"]})

    if refined["stopped"] or status == "undetermined":
        return refined

    # 3. R은 EA<4이면서 Lambda>=1인지 볼 때만 쓰는 보조 지표다(54쪽 결과 4).
    if evaluate_condition_v2(rules["CONTROL_015"]["conditions"], summary) is False:
        required.pop("core.R", None)
        for finding in refined["findings"]:
            finding["evidence"].pop("core.R", None)
        refined["limitations"] = [x for x in refined["limitations"] if not x.startswith("R은 ")]

    matched = {finding["rule_id"] for finding in refined["findings"]}
    ea_reliable = bool(matched & {"CONTROL_012", "CONTROL_013"})
    core = summary.get("core") or {}
    adj_es = core.get("Adj es")
    adj_es_valid = is_valid_control_value("core.Adj es", adj_es)
    adj_es_high = adj_es_valid and age_independent_position("Adj es", adj_es, reference) == "above"
    new_findings = []

    # 4. 신뢰성 판단(013)은 가설의 제한으로 옮기고, 소견 자리에는 자원량의 수준을 둔다.
    if "CONTROL_013" in matched:
        limit = material["reliability_limit"]
        refined["findings"] = [f for f in refined["findings"] if f["rule_id"] != "CONTROL_013"]
        # 013 경로의 연령 문장은 EA와 Adj es를 묶어 유보한다. 아래에서 지표별로 다시 판단한다.
        refined["limitations"] = [
            x for x in refined["limitations"] if not x.startswith("내담자의 연령 정보가 제공되지 않았으므로")]
        hypothesis = refined["qualified_hypothesis"]
        if hypothesis is not None:
            hypothesis["limitations"] = [
                limit["text"], *_without(hypothesis["limitations"], set(limit["replaces"]))]
        elif "core.Adj D" in required:
            refined["limitations"].append(limit["text"])

        if age_independent_position("EA", core.get("EA"), reference) == "below":
            entry = material["findings"]["EA_BELOW_ALL_AGES"]
            adj_d = to_number(required.get("core.Adj D"))
            extra = [entry["limitation_if_adj_d_not_negative"]] if adj_d is not None and adj_d >= 0 else []
            new_findings.append(_finding(
                entry, {p: required[p] for p in RELIABILITY_EVIDENCE if p in required}, extra))

    # 5. Adj es: 높다는 판단은 연령과 무관할 때만, 그 뜻은 EA를 믿을 수 있을 때만 쓴다(57쪽 결과 2).
    if adj_es_high and ea_reliable:
        required["core.Adj es"] = adj_es
        new_findings.append(_finding(
            material["findings"]["ADJ_ES_ABOVE_ALL_AGES"], {"core.Adj es": adj_es}))
    elif "core.Adj es" in required:
        limits = material["adj_es_limits"]
        refined["limitations"] = [x for x in refined["limitations"] if not x.startswith("Adj es는 ")]
        refined["limitations"].append(
            limits["above_but_ea_unreliable" if adj_es_high else "age_dependent"])

    # 6. 규칙 단계 순서를 지킨다. "규칙이 없다"는 내부 문장은 v16이 이유를 따로 적은 경우 중복이다.
    refined["findings"] = sorted([*refined["findings"], *new_findings], key=lambda f: f["step"])
    if any(x.startswith("EA와 EB 및 Lambda") for x in refined["limitations"]):
        refined["limitations"] = _without(
            refined["limitations"], {"No applicable step 3 rule established reliability."})

    return refined
