"""검증용 원 규칙과 작성용 결론 묶음을 분리한다."""
import json
from app import report_relations as rel
from app.report_narrative import _observed
from app.interpretation_rules_v2 import get_indicator_value
from app.report_decision import decide

# 명제마다 강도를 지정한다. 텍스트로 상태를 역추론하지 않는다.
CLAUSES = {
    "LEVEL_UNKNOWN": [(1, "Adj D가 실제 통제능력을 정확히 반영하지 못할 수 있음"), (4, "전반적인 통제능력 수준은 확정 불가")],
    "LOW_DEMAND_EXPLAINS": [(1, "양수 Adj D는 낮은 요구에 따른 과대추정일 수 있음"), (4, "높은 통제력의 증거로 쓰거나 전반적 수준을 정할 수 없음")],
    "DEMAND_MANY": [(4, "내적 요구가 보통 수준을 웃돎"), (1, "심리적으로 복잡한 상태")],
    "DEMAND_NOT_HIGH": [(4, "내적 요구가 많은 편은 아님"), (1, "요구가 적다면 Adj D가 통제 능력을 과대평가")],
    "RESOURCE_VS_DEMAND": [(4, "활용할 자원이 부족하지 않음"), (1, "통제의 어려움은 자원 부족보다 많은 내적 요구와 관련. 원인 확정 불가")],
    "DEMAND_EXCEEDS_RESOURCE": [(4, "수치상 요구가 자원을 웃돎"), (1, "제한된 자원에 비해 요구가 과중해 통제가 약해질 수 있음")],
    "HELD_IN": [(2, "표현하고 싶은 감정을 과도하게 내면화"), (1, "그에 따른 불안·슬픔·긴장·걱정 또는 신체 증상")],
    "NEG_SELF": [(2, "부정적 자기 측면을 남들보다 자주 검열"), (1, "그에 따른 불편감·자기비하")],
    "SCATTERED": [(2, "평소보다 산만하고 예측하기 어려운 사고"), (1, "통상 미충족 욕구가 많을 때 나타나 숙고를 방해하고 때로 주의와 집중을 저해")],
    "NOW_AT_RISK": [(3, "현재 통제 문제의 절대 위험"), (2, "사고·행동이 충동적이기 쉬움"),
                    (3, "매우 구조화된 일상적 환경 밖에서 효율적으로 기능하기 어려울 위험")],
    "SIZE_ON_BURDEN": [(2, "추가된 부담 자체는 가볍거나 중간 정도"), (1, "기존 만성 부담과 겹치며 불편을 키움")],
    "RECENT_LOAD": [(2, "평소에 상황적 부담이 추가됨"), (1, "현재 내성이 평소보다 낮아짐")],
    "NEEDS": [(1, "비전형적인 욕구 경험 또는 남들보다 성급하게 작동하여 곧 해소되는 양상. 두 가능성 모두 유지")],
    "ON_FEELING": [(2, "SumY가 m의 세 배 이상으로 사고보다 정서에 영향"), (3, "설명하기 어려운 불안·긴장·불편 가능성")],
    "CONSTRICTED": [(2, "억제·차단에 상당한 에너지 소모"), (3, "자극 과다 시 감당하기 어려운 상태에 빠질 위험")],
    "DEPRIVED_TWO_WAYS": [(1, "최근 상실과 T의 관련성이 지지되면 상황적 박탈감"),
                          (1, "검토 후 관련성이 낮다면 오래된 박탈감이 큰 친밀 욕구에서 비롯됐을 가능성")],
    "STRESS_WITH_LOSS": [(3, "최근 상실과 T의 관련성이 지지될 때에 한해 현재 부담과 그 상실이 관련될 가능성")],
    "GUILT_NOW": [(1, "연령별 기준 적용과 최근 죄책감·V의 관련성이 모두 지지될 때 현재 부담과의 연관")],
    "ASK_HISTORY": [(4, "생활사에서 사건과 해당 반응의 관련성을 확인한 범위 내에서만 구분")],
}
UNSEEN = {
    "FM": "욕구 경험과 사고의 분산", "SumC'": "감정의 내면화",
    "m": "스트레스가 사고에 미치는 영향", "SumY": "스트레스가 정서에 미치는 영향",
    "eb": "정서적 불편감", "Pure C": "정서 표현의 충동성",
    "M-": "생각의 조절", "Mnone": "생각의 조절", "R": "평소 양식과 방어의 구별",
}
LEVEL = {1: "가능성", 2: "시사", 3: "매우 높은 가능성", 4: "명시"}
STATES = {"unknown": "미확인", "supported": "관련성 지지", "unlikely": "검토 후 관련성 낮음"}
MODIFIERS = {"loss": "상실과 T", "guilt": "죄책감과 V", "either": "상실과 T 또는 죄책감과 V 중 하나 이상",
             "both": "상실과 T 및 죄책감과 V 모두"}


def history_state(history):
    history = {} if history is None else history
    if not isinstance(history, dict) or set(history) - {"loss", "guilt"}:
        raise rel.PlanError("전문가가 평가한 관련성만 입력 가능")
    if any(v not in STATES for v in history.values()):
        raise rel.PlanError("생활사 관련성 상태 오류")
    return {k: STATES[history.get(k, "unknown")] for k in ("loss", "guilt")}


def placement(item, facts):
    key = item["id"]
    if key.startswith("STOP"):
        return "해석 중단", "범위"
    if key.startswith("AGE_"):
        return "연령에 따른 한계", "제한"
    if key == "NEEDS" and "029" not in facts:
        return "내적 요구와 정서", "동반 소견"
    if item["theme"] == "avoid":
        return "복잡한 상황의 처리", "환경별 차이" if item.get("condition") else "가설"
    if item["theme"] == "inner":
        return "내적 요구와 정서", "동반 소견"
    if item["theme"] in ("recent", "state") or key in ("STRESS_WITH_LOSS", "GUILT_NOW"):
        role = "변화" if key in ("RECENT_LOAD", "RECENT_MARKED", "SIZE", "SIZE_ON_BURDEN", "LOW_EA_RECENT") else "현재"
        return "현재와 평소의 차이", role
    if key.startswith("ALT_"):
        return "평소 기능", "수정 조건"
    if item["theme"] == "history":
        return "평소 기능", "생활사"
    if key.startswith("STRUCTURED") or key == "LOW_EA_FUNCTION":
        return "평소 기능", "예외"
    if item["kind"] == "limit":
        return "평소 기능", "신뢰성·제한"
    return "평소 기능", "가설" if key in ("OVERLOAD", "OVERLOAD_LOW_EA", "RISK_USUAL", "RISK_LOW_EA", "TOLERANT", "TOLERANT_USUAL", "COPING_WEAK", "SIMILAR") else "근거와 기능"


def assemble(summary, decision):
    raw, _ = _observed(summary)
    facts = set(decision["facts"])
    items, must, allowed = [], {}, {}
    for entry in rel.load_relations()["items"]:
        if not rel._met(entry["when"], facts):
            continue
        item = rel._fill(entry, decision["outcome"])
        def values(field):
            return {p: get_indicator_value(summary, p) if name in rel.PAIRS else raw(name)
                    for name in item.get(field, []) for p in rel._paths([name])}
        cited = values("cite")
        if None in cited.values():
            if not item.get("required", True):
                continue
            absent = [rel.label(p) for p, value in cited.items() if value is None]
            raise rel.SummaryInputError("필수 근거를 확인해 주세요: " + ", ".join(absent))
        optional = {k: v for k, v in values("may_cite").items() if v is not None and k not in cited}
        required = item.get("required", True)
        items.append(dict(item, required=required, cited=cited, optional=optional))
        allowed.update({**optional, **cited})
        if required:
            must.update(cited)
    if not items or not must:
        raise rel.PlanError("작성 가능한 근거 부족")
    return items, must, allowed


def build_plan(summary, history=None):
    history = history_state(history)
    decision = decide(summary)
    facts = set(decision["facts"])
    items, must, allowed = assemble(summary, decision)
    reviews = rel._reviews(facts, items)
    groups = {}
    for item in items:
        key = item["id"]
        group, role = placement(item, facts)
        claims = CLAUSES.get(key, [(item["certainty"], item["meaning"])])
        condition = item.get("condition") if key not in CLAUSES else None
        branches = None
        if key.startswith("ALT_"):
            kind = key[4:].lower()
            condition = MODIFIERS[kind] + "의 관련성을 생활사가 뒷받침할 때만"
            change = ("평소 통제력이 대다수와 비슷하고 현재 어려움은 해당 상황과 관련될 수 있음"
                      if decision["outcome"] == "similar" else "평소 통제력은 초기 추정보다 나을 수 있음")
            claims = [(1, change)]
            branches = {"관련성 지지": claims, "검토 후 관련성 낮음": [(2, "초기 가설 유지")],
                        "미확인": [(4, "어느 쪽도 확정하지 않고 두 조건의 차이를 기술")]}
            keys = [kind] if kind in history else ["loss", "guilt"]
            states = {history[k] for k in keys}
            if kind == "both":
                selected = "검토 후 관련성 낮음" if STATES["unlikely"] in states else None
            else:
                selected = "관련성 지지" if STATES["supported"] in states else None
            selected = selected or (next(iter(states)) if len(states) == 1 else "미확인")
            relevant = ("loss", "guilt", "both") if kind == "either" else (kind,)
            supported = [k for k in keys if history[k] == STATES["supported"]]
            if supported and selected == STATES["supported"]:
                relevant = ("both" if len(supported) == 2 else supported[0],)
            elif kind == "either":
                relevant = tuple(k for k in relevant if
                                 (k == "both" and STATES["unlikely"] not in states) or
                                 (k in history and history[k] != STATES["unlikely"]))
            negative = [k for k in relevant if decision["revisions"][k] < 0]
            if negative and len(negative) != len(relevant):
                for k in relevant:
                    score = decision["revisions"][k]
                    limit = "통제 취약성이 남을 가능성" if score < 0 else "음수에 따른 취약성 유보"
                    claims.append((1, f"{MODIFIERS[k]} 관련성 지지 시 조정 점수 {score}, {limit}"))
            elif negative:
                claims.append((1, "재평가해도 부담 속 통제 취약성이 남을 가능성. 전문가 확인 전 잠정적"))
                reviews.append({"title": "잔여 취약성", "text": "조정 후에도 음수인 경우의 서술 강도 검토(49, 59~60쪽)"})
        unit = {"id": key, "required": item["required"], "pages": item["pages"], "when": item["when"],
                "alternatives": branches, "assessment": selected if branches else None,
                "condition": condition, "limits": item.get("limits"), "evidence": list(item["cited"]),
                "support": list(item["optional"]), "claims": claims, "review": bool(item.get("expert"))}
        groups.setdefault(group, {}).setdefault(role, []).append(unit)
    if "평소 기능" in groups:
        roles = groups["평소 기능"]
        groups["평소 기능"] = {k: roles[k] for k in ("가설", "수정 조건", "신뢰성·제한", "근거와 기능", "예외", "생활사") if k in roles}
    if decision["missing"]:
        names = [f"{k}({UNSEEN[k]})" if k in UNSEEN else k for k in decision["missing"]]
        reviews.append({"title": "미확인 지표", "text": ", ".join(names) + " — 값이 없거나 올바르지 않아 판단하지 않음. 실제 0과 구분"})
    if "low_ea_recent" in facts:
        reviews.append({"title": "현재 위험", "text": "평소 추정의 한계와 D의 절대 위험 강도 별도 검토(54, 87쪽)"})
    if "L:AGE" in facts or "guilt_recent" in facts:
        reviews.append({"title": "연령 미상", "text": "연령별 규준 적용 여부 확인(50~57, 82쪽)"})
    if "any_recent" in facts:
        reviews.append({"title": "평가 범위", "text": "반응별 혼합 자료와 생활사 별도 확인(76~78, 88~91쪽)"})
    if decision["revisions"]:
        reviews.append({"title": "생활사와 점수 변화", "text": "조건부 민감도 검토. 사건 존재만으로 조정 금지(59~60, 82~84쪽)"})
    # 내부 표에는 타당성 및 재평가에 사용한 값만 남긴다.
    paths = {"core.EA", "core.EB.left", "core.EB.right", "core.L", "core.R"}
    if not decision["stopped"]:
        paths.update({"core.Adj D", "core.Adj es", "core.es", "core.D", "specialIndices.CDI.score"})
        if decision["revisions"]:
            paths.update({"core.SumT", "core.SumV"})
    internal = {p: v for p, v in decision["observed"].items() if p in paths and p not in allowed}
    return dict(items=items, must=must, allowed=allowed, facts=sorted(facts), internal=internal,
                reviews=reviews, decision=decision, groups=groups, history=history)


def user_prompt(plan):
    groups = {}
    for group, roles in plan["groups"].items():
        block = groups[group] = {}
        for role, units in roles.items():
            rows = block[role] = []
            for u in units:
                row = {"핵심" if u["required"] else "선택": [LEVEL[level] + "·" + text for level, text in u["claims"]]}
                if u["alternatives"]:
                    row["관련성 판단"] = u["assessment"]
                    row["검토 후 관련성이 낮을 때"] = u["alternatives"]["검토 후 관련성 낮음"][0][1]
                if u["condition"]:
                    row["조건"] = u["condition"]
                if u["limits"]:
                    row["한계"] = u["limits"]
                if u["review"]:
                    row["잠정"] = True
                if u["evidence"]:
                    row["근거"] = [rel.label(p) for p in u["evidence"]]
                rows.append(row)
    view = {"범위": "중단 조건 우선" if plan["decision"]["stopped"] else "통제와 스트레스 내성",
            "기능별 해석": groups, "필수 수치": plan["must"]}
    if "alt" in plan["facts"] or "026" in plan["facts"] or "guilt_recent" in plan["facts"]:
        view["관련성 검토"] = {"상실과 T": plan["history"]["loss"], "죄책감과 V": plan["history"]["guilt"]}
    if "alt" in plan["facts"] and "027" in plan["facts"]:
        view["가설 연결"] = "높은 요구 때문에 평소 능력이 낮게 추정됐을 가능성을 수정 조건과 연결. 사건만으로 결론을 바꾸지 않음"
    if "low_ea_recent" in plan["facts"]:
        view["해석 한계"] = "평소 추정 신뢰도와 현재 위험을 구별. 현재 위험의 절대 강도는 검토 전 확정하지 않음"
    if "023" in plan["facts"] and "029" not in plan["facts"] and set(plan["facts"]) & {"021", "024", "025"}:
        view["연결 범위"] = "욕구 경험은 다른 내적 요구와 한 문단에서 다루되 불편의 원인으로 연결하지 않음"
    if "029" in plan["facts"] and "023" in plan["facts"]:
        view["연결 범위"] = "욕구와 회피는 인과가 아닌 조건부 병렬 관계"
    optional = {k: v for k, v in plan["allowed"].items() if k not in plan["must"]}
    if optional:
        view["선택 수치"] = optional
    return json.dumps(view, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
