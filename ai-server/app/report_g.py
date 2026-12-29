"""G: v21의 조건부 재평가 행과 반환 근거만 보완한다."""
import json
import re
from decimal import Decimal

from app import report as rp
from app.report_meaning import split_sentences
from app import report_plan as plan
def comparison(source, unit):
    kind = unit["id"][4:].lower()
    keys = ("loss", "guilt") if kind in ("either", "both") else (kind,)
    history = source["history"]
    supported = [k for k in keys if history[k] == plan.STATES["supported"]]
    selected = None
    if unit["assessment"] == plan.STATES["supported"]:
        selected = "both" if len(supported) == 2 else supported[0]
    # scores에는 현재 위험·자기중심성 필터로 제외된 가정도 있다.
    # 계획이 허용한 분기만 비교에 사용한다.
    scenarios = (*keys, "both") if kind == "either" else (kind,)
    scores = source["decision"]["revisions"]
    observed = source["allowed"] | source["internal"]
    initial = int(observed["core.Adj D"])
    return {
        "id": unit["id"], "initial": initial, "current": int(observed["core.D"]),
        "selected": selected, "relations": {k: history[k] for k in keys},
        "scenarios": {k: {"adjusted": scores[k], "higher": scores[k] > initial,
                          "residual": scores[k] < 0} for k in scenarios},
    }


def prepare(summary, history=None):
    source = plan.build_plan(summary, history)
    source["minimal"] = True
    user = plan.user_prompt(source)
    units = source["groups"].get("평소 기능", {}).get("수정 조건", [])
    if not units:
        return user, source

    view = json.loads(user)
    view.pop("가설 연결", None)
    rows = view["기능별 해석"]["평소 기능"]["수정 조건"]
    for unit, row in zip(units, rows, strict=True):
        comp = source["comparison"] = comparison(source, unit)
        if source["decision"]["outcome"] == "better":
            row["핵심"][0] = ("가능성·초기 추정이 평소 통제력을 과소평가했을 수 있어 "
                            "같은 능력을 초기 추정보다 높게 재평가할 수 있음")
        if unit["id"] == "ALT_EITHER":
            if source["decision"]["outcome"] == "similar" and all(
                    scenario["adjusted"] == 0 for key, scenario in comp["scenarios"].items()
                    if not comp["selected"] or key == comp["selected"]):
                row["핵심"][0] = "가능성·평소 통제력은 대다수와 비슷한 수준일 수 있음"
            else:
                initial = comp["initial"]
                comparisons = []
                for key, scenario in comp["scenarios"].items():
                    if comp["selected"] and key != comp["selected"]:
                        continue
                    relations = ("loss", "guilt") if key == "both" else (key,)
                    if any(comp["relations"][k] == plan.STATES["unlikely"] for k in relations):
                        continue
                    adjusted = scenario["adjusted"]
                    direction = ("초기 추정보다 높게" if adjusted > initial else
                                 "초기 추정보다 낮게" if adjusted < initial else "초기 추정과 같게")
                    comparisons.append(f"{plan.MODIFIERS[key]} 관련성 지지 시 초기 조정 점수 {initial}에서 "
                                       f"재평가 점수 {adjusted}로, 평소 통제력을 {direction} 평가")
                row["핵심"][0] = "가능성·" + (" / ".join(comparisons) or "초기 가설 유지")
            row["두 관련성이 모두 낮을 때"] = row.pop("검토 후 관련성이 낮을 때")
            row["한쪽만 낮고 다른 쪽은 미확인"] = "재평가 여부 유보"
        if comp["selected"]:
            row["지지 근거"] = plan.MODIFIERS[comp["selected"]]
        elif unit["assessment"] == plan.STATES["unknown"]:
            row["미확인 시"] = "초기 가설과 대안 모두 미결"
    return json.dumps(view, ensure_ascii=False, separators=(",", ":")), source


def _same_number(a, b):
    if {type(a), type(b)} not in ({str, int}, {str, float}):
        return False
    text = a if isinstance(a, str) else b
    return bool(re.fullmatch(r"[+-]?[0-9]+(?:\.[0-9]+)?", text)) and Decimal(str(a)) == Decimal(str(b))


def restore_evidence(raw, source):
    """원응답은 보존하고 같은 수의 표기만 원표 경로의 자료형으로 복원한다."""
    try:
        draft = rp.LLMReportOutput.model_validate_json(raw)
    except ValueError:
        raise rp.RelationsRejected("응답 형식 오류", ["응답 형식 확인"], ["FORMAT"]) from None
    seen = set()
    for section in draft.evidenceScores:
        for score in section.scores:
            name = score.name
            if name in seen or name not in source["allowed"]:
                raise rp.RelationsRejected("근거 경로 오류", [name], ["EVIDENCE_LIST"])
            seen.add(name)
            original = source["allowed"][name]
            if not rp.same_score_value(original, score.value) and not _same_number(original, score.value):
                raise rp.RelationsRejected("원표와 다른 값", [name], ["EVIDENCE_LIST"])
            score.value = original
    return draft.model_dump_json()


def revision_checks(text, source):
    """기존 비교 방향 탐지에 잔여 취약성과 두 관계의 범위 검사를 더한다."""
    comp = source.get("comparison")
    if not comp:
        return []
    sentences = split_sentences(text)
    findings = []
    scenarios = comp["scenarios"]
    active = [scenarios[comp["selected"]]] if comp["selected"] else scenarios.values()
    if all(v["residual"] for v in active):
        retained = False
        for sentence in sentences:
            for clause in re.split(r"[,;]|지만", sentence):
                if not re.search(r"취약|어려움|위험|통제 곤란", clause):
                    continue
                disappearance = re.search(
                    r"(?:취약성|어려움|곤란|위험)(?:은|는|이|가|도)?\s*(?:거의 |완전히 |더는 |더 이상 )?"
                    r"(?:사라[졌진질]|남지 않|없[어다기는을]|해소되(?!지)|낮다|나타나지 않)|취약하지 않", clause)
                qualified = bool(disappearance and re.search(
                    r"(?:볼|단정할|말할) 수(?:는|가)? 없|(?:단정|확정)하기 어렵|다고 보기 어렵",
                    clause[disappearance.start():]))
                if disappearance and not qualified:
                    findings.append(("RESIDUAL_REVERSED", clause))
                elif qualified or re.search(r"남|지속|여전|계속|이어질|해소되지 않|사라지지 않", clause):
                    retained = True
        if not retained and not findings:
            findings.append(("RESIDUAL_REVIEW", "조정 후 남는 취약성의 근거 문장 확인"))
    if comp["id"] == "ALT_EITHER":
        for sentence in sentences:
            for clause in re.split(r"[,;]|지만", sentence):
                scope = re.search(
                    r"(?:한쪽|한 가지|하나|관련성만|(?:상실|죄책감)(?:과 [TV])?의? 관련성)"
                    r".{0,18}낮.{0,32}(?:초기|처음|최초|기존)(?:의)? (?:가설|추정).{0,12}(?:유지|그대로)", clause)
                if re.search(r"(?:모두|둘 다|양쪽).{0,6}낮|상실.{0,15}죄책감.{0,12}낮|죄책감.{0,15}상실.{0,12}낮", clause):
                    scope = None
                target = re.search(
                    r"죄책감(?:으로 인해| 때문에).{0,15}박탈감|죄책감이.{0,10}박탈감.{0,8}(?:일으|일으켰|유발|초래|낳)|"
                    r"박탈감(?:은|이|의 원인은).{0,16}죄책감(?: 때문|에서 비롯|으로 인)", clause)
                for match, code in ((scope, "HISTORY_SCOPE_CONFLICT"), (target, "HISTORY_TARGET")):
                    if match and not re.search(r"모두 낮", match.group()) and not re.search(
                            r"않|아니|없|유보|어렵|정하지 못|미결", clause[match.end():]):
                        findings.append((code, clause))
    return findings


def check(raw, source):
    normalized = restore_evidence(raw, source)
    findings = revision_checks(json.loads(normalized)["content"], source)
    output, notes = rp.check_relations_output(normalized, source)
    return output, notes + [{"code": code, "message": "재평가 의미 검토", "sentence": detail}
                            for code, detail in findings]
