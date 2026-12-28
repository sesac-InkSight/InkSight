"""해석 자료 2차 후보(control_material="refined2"). 1차 후보의 결과를 받아 다음만 바꾼다.

- 본문에 쓸 제한(limitations)과 작성자만 지킬 금지 사항(writer_only)을 나눈다.
- 신뢰성 판단(CONTROL_012)은 소견에서 빼고 근거 값만 통제능력 해석에 붙인다.
- 신뢰성이 확보된 해석을 교재의 강도로 쓴다. 신뢰성이 낮은 해석의 문장은 그대로 둔다.
- 풍부한 자원, 연령에 따른 제한, 평가 중단의 이유와 R을 더한다.
엔진의 판정(hypothesis_status)과 점수 값은 바꾸지 않는다. 문구와 쪽수는 control_material_v2.json에 있다.
"""
import json
from copy import deepcopy

from app.interpretation_rules_v2 import get_indicator_value, is_valid_control_value, to_number
from app.report_control_material import (
    MATERIAL_PATH as V1_PATH, RELIABILITY_EVIDENCE, age_independent_position, refine_control_context)
from app.report_interpretation_v2 import load_control_knowledge_v2

MATERIAL_PATH = V1_PATH.with_name("control_material_v2.json")
FEW_RESPONSES = 17                                                       # 54쪽 결과 4


def load_control_material_v2():
    data = json.loads(MATERIAL_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control material")
    return data


def low_for_some_ages(value, reference):
    """어떤 연령에서는 범위 아래이고 다른 연령에서는 아니면 True(50쪽)."""
    number = to_number(value)
    if number is None:
        return False
    lows = [band[0] for band in reference["EA"].values()
            if isinstance(band, list) and len(band) == 2 and all(isinstance(x, int) for x in band)]
    return min(lows) <= number < max(lows)


def _items(context):
    items = [*context["findings"], *context["independent_findings"]]
    return items + [context[key] for key in ("active_hypothesis", "qualified_hypothesis", "recent_control")
                    if context[key]]


def refine_control_context_v2(context, summary):
    """prepare_report_context_v16의 결과를 받아 새 자료를 돌려준다. 입력은 바꾸지 않는다."""
    material = load_control_material_v2()
    knowledge = load_control_knowledge_v2()
    rules = {rule["rule_id"]: rule for rule in knowledge["rules"]}
    reference = knowledge["normative_reference"]

    refined = deepcopy(refine_control_context(context, summary))
    required = refined["required_evidence"]
    writer_only = []

    if any(f["rule_id"] == "CONTROL_015" for f in refined["findings"]):
        _explain_stop(refined, summary, material["stopped_evaluation"], writer_only)
    elif refined["hypothesis_status"] == "supported":
        _strengthen_supported(refined, rules, reference, material, writer_only)

    for finding in (*refined["findings"], *refined["independent_findings"]):
        rewrite = material["rewritten_interpretations"].get(finding["rule_id"])
        if rewrite:
            finding["interpretation"] = rewrite["interpretation"]

    # 제한 문장 나누기. 목록에 없는 문장은 본문용으로 남겨 조용히 사라지지 않게 한다.
    adj_d = to_number(required.get("core.Adj D"))
    rich = any(f["rule_id"] == material["findings"]["EA_ABOVE_ALL_AGES"]["rule_id"] for f in refined["findings"])
    for holder in (refined, *_items(refined)):
        kept = []
        for text in holder["limitations"]:
            for_report, for_writer = _split(text, material, adj_d, rich)
            kept += [x for x in for_report if x not in kept]
            writer_only += for_writer
        holder["limitations"] = kept

    if writer_only:
        refined["writer_only"] = {"note": material["writer_only_note"], "rules": list(dict.fromkeys(writer_only))}
    return refined


def _split(text, material, adj_d, rich):
    """(본문용, 작성자용)을 돌려준다."""
    if text in material["split_limitations"]:
        parts = material["split_limitations"][text]
        return [parts["report"]], [parts["writer_only"]]
    if text in material["writer_only_limitations"]:
        return [], [material["writer_only_limitations"][text] or text]

    special = material["context_dependent_limitations"]
    if text == special["distress"] and adj_d is not None and adj_d < 0:
        return [], [text]                      # 이미 통제의 어려움을 말하는 글에서는 읽는 사람을 헷갈리게 한다
    if text == special["adaptation"]:
        # 풍부한 자원 소견에 같은 뜻의 제한(50쪽)이 있으면 본문에서 되풀이하지 않는다
        return ([], [text]) if rich else ([special["adaptation_report"]], [])
    return [text], []


def _explain_stop(refined, summary, material, writer_only):
    """54쪽 결과 4: 중단의 이유와 R을 전달한다. 53쪽의 회피유형 설명은 전문가 답 전이라 넣지 않는다."""
    finding = next(f for f in refined["findings"] if f["rule_id"] == "CONTROL_015")
    sentences = [material["interpretation"]]
    responses = get_indicator_value(summary, "core.R")
    if is_valid_control_value("core.R", responses):
        few = to_number(responses) < FEW_RESPONSES
        sentences.append(material["few_responses" if few else "enough_responses"])
        finding["evidence"] = {**finding["evidence"], "core.R": responses}
        refined["required_evidence"]["core.R"] = responses
    finding["interpretation"] = " ".join(sentences)
    finding["limitations"] = [*finding["limitations"], material["limitation"]]
    writer_only += material["writer_only"]


def _strengthen_supported(refined, rules, reference, material, writer_only):
    """54쪽 결과 1(CONTROL_012)이 충족된 상태에서만 부른다."""
    required = refined["required_evidence"]
    hypothesis = refined["active_hypothesis"]
    rule_id = hypothesis["rule_id"]
    ea, adj_d = required["core.EA"], to_number(required["core.Adj D"])
    position = age_independent_position("EA", ea, reference)
    evidence = {path: required[path] for path in RELIABILITY_EVIDENCE}

    # 신뢰성 소견은 본문 문장이 되지 않게 빼고, 근거 값은 자원 소견이나 통제능력 해석에 붙인다.
    refined["findings"] = [f for f in refined["findings"] if f["rule_id"] != "CONTROL_012"]
    writer_only.append(material["reliability"]["supported_writer_only"])

    if position == "above":
        entry = material["findings"]["EA_ABOVE_ALL_AGES"]
        refined["findings"].insert(0, {
            "rule_id": entry["rule_id"], "step": entry["step"], "action": "supplement",
            "interpretation": entry["interpretation"], "limitations": list(entry["limitations"]),
            "evidence": evidence})
    else:
        hypothesis["evidence"] = {**hypothesis["evidence"], **evidence}
        level = material["resource_level"]
        writer_only.append(level["writer_only"])
        # 52쪽 결과 6: 자원이 적은 연령이면 0 이상인 Adj D를 그대로 믿을 수 없어 결론이 달라진다.
        if adj_d >= 0 and low_for_some_ages(ea, reference):
            refined["limitations"].append(level["changes_conclusion"])

    # +인 Adj D는 자원이 모든 연령에서 평균을 넘을 때만 교재가 그대로 타당하다고 본다(51쪽 결과 2, 4).
    entry = material["supported_hypotheses"].get(rule_id)
    if rule_id == material["high_tolerance"]["rule_id"] and position == "above":
        entry = material["high_tolerance"]
    if entry:
        original = rules[rule_id]["interpretation"]
        if original not in hypothesis["interpretation"]:
            raise ValueError(f"Unexpected interpretation for {rule_id}")
        hypothesis["interpretation"] = hypothesis["interpretation"].replace(original, entry["interpretation"])
        hypothesis["limitations"] = [x for x in hypothesis["limitations"]
                                     if material["replaced_by_interpretation"].get(x) != rule_id]
