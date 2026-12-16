"""정답 세트 도구 (워크북 기호화 연습).

    python gold.py check            # 정답 문자열을 모두 읽어 보고, 통계를 낸다
    python gold.py show wb003       # 한 문항의 AI 입력문과 정답 JSON을 본다
    python gold.py promptfoo > tests.jsonl   # Promptfoo 테스트 파일로 내보낸다

다른 코드(Python AI 서버, 평가 스크립트)에서는 load(), model_input(), gold_json(), score()를 가져다 쓴다.
"""
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
PRIVATE = HERE.parent

DETS = ["FC'", "C'F", "FM", "FC", "CF", "Cn", "C'", "FT", "TF", "FV", "VF", "FY", "YF", "Fr", "rF", "FD",
        "M", "m", "C", "T", "V", "Y", "F"]
CONTENTS = {"H", "(H)", "Hd", "(Hd)", "Hx", "A", "(A)", "Ad", "(Ad)", "An", "Art", "Ay", "Bl", "Bt", "Cg",
            "Cl", "Ex", "Fd", "Fi", "Ge", "Hh", "Ls", "Na", "Sc", "Sx", "Xy", "Id"}
SPECIALS = {"DV1", "DV2", "DR1", "DR2", "INCOM1", "INCOM2", "FABCOM1", "FABCOM2", "CONTAM", "ALOG", "PSV",
            "AB", "AG", "COP", "MOR", "PER", "CP", "GHR", "PHR"}
# 책 표기 → 표준 표기
SPECIAL_ALIAS = {"INC": "INCOM1", "INC2": "INCOM2", "FAB": "FABCOM1", "FAB2": "FABCOM2", "DV": "DV1", "DR": "DR1"}
# 책 정답에만 있는 내용 기호: 엑스너 목록에 없는 내용은 Id(개별 내용)로 읽는다 (wb188 "Oil")
CONTENT_ALIAS = {"Oil": "Id"}
# 책 정답의 Z 숫자가 카드 Z값 표와 맞지 않는 반응: 결정도대로 정한 종류를 쓴다
# wb250: 카드 VII Dd+ 두 동물 몸이 붙어 있음 → ZA(1.0). 책은 2.5(VII의 ZW 값)로 인쇄됨
Z_KIND_OVERRIDE = {"wb250": "ZA"}
# 프로그램이 정하는 값: AI 평가에서 뺀다
PROGRAM_SPECIALS = {"GHR", "PHR"}

LOC_RE = re.compile(r"^(W|Dd|D)(S?)(v/\+|\+|o|v)\s*(\d*)$")


def parse_code(ans: str) -> dict:
    """'D+1 Mao 2 H,Id P 3.0 COP,GHR' 같은 책 표기를 필드로 나눈다."""
    toks = ans.split()
    # 영역: 'D+1' 또는 'D+' '1'
    head = toks.pop(0)
    if toks and toks[0].isdigit() and not re.search(r"\d$", head):
        head += toks.pop(0)
    m = LOC_RE.match(head)
    if not m:
        raise ValueError(f"영역을 읽지 못함: {head}")
    loc, s, dq, num = m.groups()
    area = "W" if loc == "W" else f"{loc}{num}"

    # 결정인 + 형태질: 'Mao', 'mp.FD-', 'C', 'Ma.Co'
    det_tok = toks.pop(0)
    fq = "none"
    if det_tok[-1] in "+ou-" and not det_tok.endswith(("Cn",)):
        last = det_tok.split(".")[-1]
        # 'C', 'Cn', 'Y' 같이 형태 없는 결정인 뒤에는 형태질이 없다
        if last[-1] in "+ou-":
            fq, det_tok = det_tok[-1], det_tok[:-1]
    dets = []
    for part in det_tok.split("."):
        mm = re.match(r"^(FM|M|m)(a-p|a|p)?$", part)
        if mm:
            dets.append(mm.group(1) + (mm.group(2) or ""))
            continue
        if part not in DETS:
            raise ValueError(f"결정인을 읽지 못함: {part} ({ans})")
        dets.append(part)

    pair = False
    if toks and toks[0] == "2":
        pair = True
        toks.pop(0)

    cont, specials = [], []
    popular, z = False, None
    for t in toks:
        if t == "P":
            popular = True
        elif re.fullmatch(r"\d+\.\d", t):
            z = float(t)
        else:
            for x in t.split(","):
                x = CONTENT_ALIAS.get(x, SPECIAL_ALIAS.get(x, x))
                if x in CONTENTS:
                    cont.append(x)
                elif x in SPECIALS:
                    specials.append(x)
                else:
                    raise ValueError(f"내용/특수점수를 읽지 못함: {x} ({ans})")
    return {"area": area, "s": bool(s), "dq": dq, "det": dets, "fq": fq, "pair": pair,
            "cont": cont, "p": popular, "z": z, "sp": specials}


def z_kind(card: str, area: str, z):
    """Z 점수 숫자를 '맞다고 볼 종류'(ZW/ZA/ZD/ZS)로 바꾼다. 여럿이면 '|'로 잇는다.

    서비스(Spring RuleChecker)는 모델이 고른 종류를 카드 Z값 표로 숫자로 바꾸고, W 응답이면 ZW 값과 비교해
    큰 값을 준다(엑스너: 여러 Z가 해당하면 가장 큰 값). 그래서 그 규칙으로 정답 숫자가 나오는 종류를 모두 정답으로 본다.
    (12-12 고침: 전에는 W면 무조건 ZW로 봐서, 정답 숫자가 ZA·ZS 값인 W 응답 23개를 잘못 채점했다)
    """
    if z is None:
        return None
    table = _card_tables()[card]["z"]
    names = {"adjacent": "ZA", "distant": "ZD", "space": "ZS"}
    if area == "W":
        w = table["W"]
        kinds = (["ZW"] if w == z else []) + [names[k] for k, v in table.items()
                                               if k in names and v is not None and max(w, v) == z]
        if not kinds:
            raise ValueError(f"카드 {card} W 응답에 Z {z}가 나올 수 없음")
        return "|".join(kinds)
    kinds = [names[k] for k, v in table.items() if k in names and v == z]
    if not kinds:
        raise ValueError(f"카드 {card}에 Z {z}가 없음")
    return "|".join(kinds)


_cache = {}


def _card_tables():
    if "ct" not in _cache:
        _cache["ct"] = json.loads((PRIVATE / "card-tables.json").read_text(encoding="utf-8"))
    return _cache["ct"]


def _area_map():
    if "am" not in _cache:
        _cache["am"] = json.loads((PRIVATE / "area-map.json").read_text(encoding="utf-8"))["cards"]
    return _cache["am"]


def _inside(polys, x, y):
    for poly in polys:
        inside = False
        j = len(poly) - 1
        for i in range(len(poly)):
            xi, yi = poly[i]
            xj, yj = poly[j]
            if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
                inside = not inside
            j = i
        if inside:
            return True
    return False


def s_candidate(card: str, area: str, s_in_answer: bool):
    """프로그램의 'S 후보'를 흉내 낸다. 반환: (후보 여부, 근거)

    - W: 카드에 흰 영역이 있으면 후보 (전체를 썼으니 흰 영역도 포함)
    - 지도에 있는 D 영역: 그 영역의 20% 이상이 흰 영역과 겹치면 후보 (LocationJudge.SPACE_MIN과 같은 기준)
    - 지도에 없는 영역(Dd 등): 동그라미 위치를 알 수 없으므로 정답에 S가 있으면 후보로 둔다
    """
    areas = _area_map().get(card, {}).get("areas", [])
    whites = [a for a in areas if a["kind"] == "S"]
    if area == "W":
        return bool(whites), "W이고 카드에 흰 영역 있음" if whites else "카드에 흰 영역 없음"
    target = next((a for a in areas if a["code"] == area and a["kind"] != "S"), None)
    if target is None:
        return s_in_answer, "영역 지도에 없음 → 정답의 S를 따름"
    n = hit = white = 0
    g = 60
    for i in range(g):
        for j in range(g):
            x, y = (i + .5) / g, (j + .5) / g
            if _inside(target["polygons"], x, y):
                n += 1
                if any(_inside(w["polygons"], x, y) for w in whites):
                    white += 1
    ratio = white / n if n else 0
    return ratio >= 0.20, f"흰 영역과 겹침 {ratio:.0%}"


def load(path=HERE / "workbook.jsonl", *, with_space_candidates=True):
    items = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            it = json.loads(line)
            it["gold"] = parse_code(it["ans"])
            if with_space_candidates:
                it["s_cand"], it["s_cand_why"] = s_candidate(it["card"], it["gold"]["area"], it["gold"]["s"])
            items.append(it)
    return items


def model_input(it) -> str:
    """AI에 보내는 반응 1개 입력문. 짧고 고정된 줄 형식(토큰 절약)."""
    lines = [f"카드: {it['card']}" + (f" (방향 {it['rot']})" if it.get("rot") else ""),
             f"영역: {it['gold']['area']}",
             f"S 후보: {'예' if it['s_cand'] else '아니오'}",
             f"반응: {it['resp']}",
             "질문 단계:",
             it["inq"]]
    return "\n".join(lines)


def gold_json(it) -> dict:
    """AI가 내야 할 답(출력 스키마와 같은 모양). 프로그램이 정하는 GHR/PHR, Z 숫자는 뺀다."""
    g = it["gold"]
    return {"dq": g["dq"], "det": g["det"], "fq": g["fq"], "pair": g["pair"], "cont": g["cont"],
            "p": g["p"], "z": Z_KIND_OVERRIDE.get(it["id"]) or z_kind(it["card"], g["area"], g["z"]),
            "sp": [x for x in g["sp"] if x not in PROGRAM_SPECIALS],
            "s": g["s"]}


def score(pred: dict, it) -> dict:
    """항목별 맞음/틀림. 목록 항목(결정인, 내용, 특수점수)은 순서 없이 비교하고, 내용은 첫째(1차 내용)도 따로 본다."""
    g = gold_json(it)
    r = {}
    for k in ("dq", "fq", "pair", "p", "s"):
        r[k] = pred.get(k) == g[k]
    r["det"] = sorted(pred.get("det", [])) == sorted(g["det"])
    r["cont"] = sorted(pred.get("cont", [])) == sorted(g["cont"])
    r["cont1"] = bool(pred.get("cont")) and pred["cont"][0] == g["cont"][0]
    r["sp"] = sorted(pred.get("sp", [])) == sorted(g["sp"])
    gz = g["z"]
    r["z"] = (pred.get("z") is None) if gz is None else (pred.get("z") in gz.split("|"))
    r["all"] = all(r[k] for k in ("dq", "det", "fq", "pair", "cont", "p", "z", "sp", "s"))
    return r


def _main(argv):
    cmd = argv[1] if len(argv) > 1 else "check"
    items = load()
    if cmd == "check":
        from collections import Counter
        c = Counter()
        for it in items:
            g = gold_json(it)
            c["반응"] += 1
            c["S 후보"] += it["s_cand"]
            c["S 정답"] += it["gold"]["s"]
            c["혼합 결정인"] += len(g["det"]) > 1
            c["특수점수 있음"] += bool(g["sp"])
            c["Z 있음"] += g["z"] is not None
            if it["gold"]["s"] and not it["s_cand"]:
                print("주의: 정답은 S인데 후보가 아님", it["id"])
        print(dict(c))
        avg = sum(len(model_input(it)) for it in items) / len(items)
        print(f"입력문 평균 {avg:.0f}자")
    elif cmd == "show":
        it = next(i for i in items if i["id"] == argv[2])
        print(model_input(it))
        print("---")
        print(json.dumps(gold_json(it), ensure_ascii=False))
        print("S 후보 근거:", it["s_cand_why"])
    elif cmd == "promptfoo":
        for it in items:
            print(json.dumps({"description": it["id"],
                              "vars": {"input": model_input(it), "id": it["id"]},
                              "metadata": {"part": it["part"], "card": it["card"]},
                              "assert": [{"type": "python", "value": "file://promptfoo_assert.py"}]},
                             ensure_ascii=False))
    else:
        print(__doc__)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    _main(sys.argv)
