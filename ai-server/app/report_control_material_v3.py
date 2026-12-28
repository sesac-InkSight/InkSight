"""해석 자료 최종 후보(control_material="refined3"). 2차 후보의 결과를 받아 다음만 바꾼다.

- 평가 중단의 제한을 통제능력의 어느 쪽도 암시하지 않는 문장으로 바꾼다.
- FM, SumT, Adj D=-1의 문장을 교재의 조건과 강도가 남도록 다듬는다.
- 새로운 인과관계, 강도 변경, 반복 요약을 막는 작성자용 규칙을 더한다.
엔진의 판정, 적용 조건, 근거 값은 바꾸지 않는다. 문구와 쪽수는 control_material_v3.json에 있다.
"""
import json
from copy import deepcopy

from app.report_control_material_v2 import (
    MATERIAL_PATH as V2_PATH, _items, load_control_material_v2, refine_control_context_v2)

MATERIAL_PATH = V2_PATH.with_name("control_material_v3.json")


def load_control_material_v3():
    data = json.loads(MATERIAL_PATH.read_text(encoding="utf-8"))
    if data.get("schema_version") != "1.0" or data.get("cluster") != "control":
        raise ValueError("Invalid control material")
    return data


def refine_control_context_v3(context, summary):
    """prepare_report_context_v16의 결과를 받아 새 자료를 돌려준다. 입력은 바꾸지 않는다."""
    material, previous = load_control_material_v3(), load_control_material_v2()
    refined = deepcopy(refine_control_context_v2(context, summary))
    old_texts = {**previous["supported_hypotheses"], **previous["rewritten_interpretations"]}
    items, rules = _items(refined), []

    for item in items:
        entry = material["replaced_interpretations"].get(item.get("rule_id"))
        if entry is None:
            continue
        old = old_texts[item["rule_id"]]["interpretation"]
        # 신뢰성이 낮은 가설은 2차 후보에서도 다른 문장을 쓴다. 그 문장은 그대로 둔다.
        if old in item["interpretation"]:
            item["interpretation"] = item["interpretation"].replace(old, entry["interpretation"])
            if "writer_only" in entry:
                rules.append(entry["writer_only"])

    stop, old = material["stopped_evaluation"], previous["stopped_evaluation"]["limitation"]
    stopped = [item for item in items if old in item["limitations"]]
    for item in stopped:
        item["limitations"] = [stop["limitation"] if x == old else x for x in item["limitations"]]
    if stopped:
        rules.append(stop["writer_only"])
    elif items:
        rules += material["common_writer_only"]

    if rules:
        writer_only = refined.setdefault("writer_only", {"note": previous["writer_only_note"], "rules": []})
        writer_only["rules"] = list(dict.fromkeys([*writer_only["rules"], *rules]))
    return refined
