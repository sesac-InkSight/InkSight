"""AI 출력에 대한 엑스너 기호 조합 규칙 검사 (v2의 "규칙 위반이면 한 번 다시 묻기"와 평가에서 쓴다).

Spring의 CodeLine.validate()/validateFor()와 RuleChecker의 조직화(Z) 검사 중
**표 없이 기호만 보고 판단할 수 있는 규칙**을 옮겼다. 형태질 표·평범반응 표·영역 인접 판단·GHR/PHR은
Spring이 계속 맡는다(최종 관문은 Spring). 규칙을 바꾸면 두 곳을 같이 고치고,
tests/test_rules.py(정답 세트 전체가 규칙을 통과하는지)로 확인한다.
"""
from .symbols import ROMAN

NO_FORM = {"C", "Cn", "C'", "T", "V", "Y"}
MAY_LACK_FORM = {"M", "m", "C", "Cn", "C'", "T", "V", "Y"}
CHROMATIC = {"FC", "CF", "C", "Cn"}
ACHROMATIC_CARDS = {"I", "IV", "V", "VI", "VII"}
MOVEMENT_BASES = ("M", "FM", "m")
COMBINATION_SPECIALS = ("DV", "DR", "INCOM", "FABCOM", "ALOG")
Z_TABLE_KEYS = {"ZW": "W", "ZA": "adjacent", "ZD": "distant", "ZS": "space"}


def possible_z(out: dict, location: str | None) -> list[str]:
    """부호만으로 배제할 수 없는 Z 활동. 대상의 관계나 공간 통합은 근거를 따로 확인한다."""
    if out["fq"] == "none" or out["dq"] == "v":
        return []
    allowed = ["ZW"] if location in (None, "W") else []
    if out["dq"] in ("+", "v/+"):
        allowed.extend(("ZA", "ZD"))
    if out["s"]:
        allowed.append("ZS")
    return allowed


def content_issues(contents: list[str]) -> list[str]:
    issues = []
    nature = {"Na", "Bt", "Ls"} & set(contents)
    if len(nature) > 1:
        issues.append("Na가 해당하면 Bt·Ls를 빼고, Na 없이 Bt·Ls가 함께 해당하면 하나만 고르세요.")
    if {"Xy", "An"} <= set(contents):
        issues.append("Xy를 썼으면 An을 이차 내용으로 함께 쓰지 않습니다.")
    return issues


def base_of(det: str) -> str:
    """'Ma', 'FMp', 'ma-p' → 'M', 'FM', 'm'. 그 밖의 결정인은 그대로."""
    for b in ("FM", "M", "m"):
        if det.startswith(b) and det[len(b):] in ("a", "p", "a-p"):
            return b
    return det


def check(out: dict, card: str | int, location: str | None) -> list[str]:
    """규칙 위반 목록(한국어). 비어 있으면 통과.

    out: LLM 출력 형식(dq, det, fq, pair, cont, p, z, sp, s)
    card: 로마 숫자(I~X) 또는 카드 번호(1~10)
    location: 프로그램이 정한 반응영역 W, D, Dd. 모르면 None(영역 관련 규칙은 건너뜀)
    """
    if isinstance(card, int):
        card = ROMAN[card - 1]
    dq, fq, z, s = out["dq"], out["fq"], out["z"], out["s"]
    dets = list(out["det"])
    bases = [base_of(d) for d in dets]
    sp = set(out["sp"])
    issues = []

    if len(dets) > 1 and "F" in dets:
        issues.append("순수 형태(F)는 다른 결정인과 혼합하지 않습니다.")
    for m in MOVEMENT_BASES:
        if bases.count(m) > 1:
            issues.append(f"같은 운동 결정인은 한 번만 씁니다. 능동과 수동이 함께면 {m}a-p로 적습니다.")
    if out["pair"] and ("Fr" in dets or "rF" in dets):
        issues.append("반사(Fr, rF)를 채점하면 쌍반응(pair)은 false입니다.")
    if all(b in NO_FORM for b in bases) and fq != "none":
        issues.append("형태가 없는 결정인(C, C', T, V, Y, Cn)만 있으면 형태질은 none입니다.")
    if any(b not in MAY_LACK_FORM for b in bases) and fq == "none":
        issues.append("형태가 있는 결정인이 있으므로 형태질(+, o, u, -)이 있어야 합니다.")
    if fq == "+" and dq == "v":
        issues.append("발달질 v에는 형태질 +를 쓰지 않습니다.")
    if "Cn" in dets and len(dets) > 1:
        issues.append("색채 명명(Cn)은 다른 결정인과 혼합하지 않습니다.")
    if card in ACHROMATIC_CARDS and CHROMATIC & set(dets):
        issues.append(f"카드 {card}는 무채색 카드라 유채색 결정인(FC, CF, C, Cn)을 쓸 수 없습니다.")

    # 조직화 활동(Z)
    if z != "none":
        if fq == "none":
            issues.append("형태가 없는 반응에는 조직화 활동(z)을 주지 않습니다.")
        if dq == "v":
            issues.append("발달질 v에는 조직화 활동(z)을 주지 않습니다.")
        if z in ("ZA", "ZD") and dq not in ("+", "v/+"):
            issues.append(f"{z}는 발달질 + 또는 v/+일 때만 줍니다.")
        if z == "ZS" and not s:
            issues.append("ZS는 흰 공간(s)을 함께 썼을 때만 줍니다.")
        if location is not None:
            if z == "ZW" and location != "W":
                issues.append("ZW는 반응영역이 W일 때만 줍니다.")
            if location != "W" and dq == "o" and not s:
                issues.append("W가 아닌 발달질 o 반응에는 조직화 활동(z)을 주지 않습니다(흰 공간을 함께 쓴 ZS만 예외).")
    elif location == "W" and dq != "v" and fq != "none":
        issues.append("발달질 v가 아닌 W 반응은 형태가 있으면 조직화 활동이 ZW입니다.")

    # 특수점수
    if {"AG", "COP"} & sp and not any(b in MOVEMENT_BASES for b in bases):
        issues.append("AG, COP는 운동 결정인(M, FM, m)이 있는 반응에만 붙입니다.")
    if "CONTAM" in sp and any(x.startswith(COMBINATION_SPECIALS) for x in sp if x != "CONTAM"):
        issues.append("CONTAM이 있으면 DV·DR·INCOM·FABCOM·ALOG는 더하지 않습니다.")
    if "CP" in sp and CHROMATIC & set(dets):
        issues.append("색채 투사(CP)에는 유채색 결정인(FC, CF, C, Cn)을 쓰지 않습니다. 음영을 색으로 말했으면 FY·YF·Y로 적습니다.")
    for a, b in (("DV1", "DV2"), ("DR1", "DR2"), ("INCOM1", "INCOM2"), ("FABCOM1", "FABCOM2")):
        if a in sp and b in sp:
            issues.append(f"{a}과 {b}는 함께 쓸 수 없습니다(높은 수준 하나만).")
    return issues
