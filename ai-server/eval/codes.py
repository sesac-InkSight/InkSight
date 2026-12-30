"""부호 한 줄을 항목별로 나눈다(Spring CodeLine.format 형식과 워크북 표기 모두).

예: "Do Mp.FCo (2) H,Cg P 1.0 COP GHR", "D+1 Mao 2 H,Id P 3.0 COP,GHR"
사용 기록 분석(feedback_report.py)에서 AI 초안과 확정 부호를 항목별로 비교할 때 쓴다.
"""
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from app.symbols import CONTENTS  # noqa: E402

ALIAS = {"INC": "INCOM1", "INC2": "INCOM2", "FAB": "FABCOM1", "FAB2": "FABCOM2", "DV": "DV1", "DR": "DR1"}
_LOC = re.compile(r"^(W|Dd|D)\d*(S?)(v/\+|\+|o|v)(\d*)$")  # 번호: 서비스는 발달질 앞, 워크북은 뒤
_Z = re.compile(r"^\d+(\.\d)?$")
FIELDS = ("loc", "s", "dq", "det", "fq", "pair", "cont", "p", "z", "sp")
FIELD_NAMES = {"loc": "반응영역", "s": "S", "dq": "발달질", "det": "결정인", "fq": "형태질", "pair": "쌍반응",
               "cont": "반응내용", "p": "평범반응", "z": "Z", "sp": "특수점수"}


def parse(code: str) -> dict | None:
    if not code or not code.strip():
        return None
    toks = code.replace(",", " ").split()
    head = toks.pop(0)
    if toks and toks[0].isdigit() and not re.search(r"\d$", head) and toks[0] not in ("2",):
        head += toks.pop(0)
    m = _LOC.match(head)
    if not m or not toks:
        return None
    loc, s, dq, _ = m.groups()
    det_tok = toks.pop(0)
    fq = "none"
    if det_tok and det_tok[-1] in "+ou-" and not det_tok.endswith("Cn"):
        fq, det_tok = det_tok[-1], det_tok[:-1]
    out = {"loc": loc, "s": bool(s), "dq": dq, "det": sorted(det_tok.split(".")), "fq": fq,
           "pair": False, "cont": [], "p": False, "z": None, "sp": []}
    for t in toks:
        if t in ("(2)", "2") and not out["cont"]:
            out["pair"] = True
        elif t == "P":
            out["p"] = True
        elif _Z.match(t) and "." in t:
            out["z"] = float(t)
        elif t in CONTENTS:
            out["cont"].append(t)
        else:
            out["sp"].append(ALIAS.get(t, t))
    out["sp"] = sorted(x for x in out["sp"] if x not in ("GHR", "PHR"))
    return out


def diff(ai: dict | None, final: dict | None) -> list[str]:
    """두 부호에서 달라진 항목 이름. 하나라도 읽지 못하면 ['읽기 실패']."""
    if ai is None or final is None:
        return ["읽기 실패"]
    res = []
    for f in FIELDS:
        a, b = ai[f], final[f]
        if f == "cont":  # 1차 내용 순서는 따로 보지 않고 집합으로 비교
            a, b = sorted(a), sorted(b)
        if a != b:
            res.append(f)
    return res
