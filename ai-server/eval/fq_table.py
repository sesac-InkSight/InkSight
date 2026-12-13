"""형태질 표 A 적용 (평가용).

Spring RuleChecker.findFq와 같은 방법으로 표 A에서 형태질을 찾는다.
v4부터 서비스는 표에서 찾은 형태질을 AI 답 대신 쓴다(표에 없을 때만 AI 값).
평가에서도 같은 처리를 해야 "서비스가 실제로 내는 답"을 잰다.

표 파일은 private-data/fq-table.json (Spring refdata와 같은 파일).
"""
import json
import re
from functools import lru_cache
from pathlib import Path

from app.rules import NO_FORM, base_of

TABLE = Path(__file__).resolve().parents[2] / "private-data" / "fq-table.json"


@lru_cache(maxsize=1)
def _cards() -> dict:
    return json.loads(TABLE.read_text(encoding="utf-8"))["cards"]


def _mentions(text: str, head: str) -> bool:
    """한 글자 항목(새, 배 등)은 낱말로 쓰였을 때만(뒤에 조사 한 글자까지) 맞는 것으로 본다."""
    if len(head) >= 2:
        return head in text
    return any(t.startswith(head) and len(t) <= 2 for t in re.split(r"[\s,.!?]+", text))


def _head(item: str) -> str:
    return re.split(r"[(,，]", item)[0].strip()


def area_codes(area: str, space: bool) -> list[str]:
    """정답 영역(D3 등)과 흰 공간 여부로 표에서 찾을 영역 이름들. 표에는 DdS23처럼 S가 붙은 제목이 있다."""
    if area == "W":
        return ["W"]
    codes = [area]
    if space:
        codes.append(re.sub(r"^(Dd|D)", r"\1S", area))
    return codes


def rotation_of(e: dict) -> str | None:
    """표 항목의 방향 조건: v(거꾸로), < >(옆으로), 없으면 None(바로 본 위치)"""
    if e.get("v"):
        return "v"
    return e.get("rot") or None


def entries(card: str, areas: list[str]) -> list[dict]:
    """표시한 영역들의 표 항목 전부 [{item, fq, rot}]. 서비스에서 Spring이 AI 서버로 보내는 것과 같은 목록.
    같은 이름이라도 방향 조건이 다르면 따로 둔다(v5 fq_rotation이 방향으로 고른다)."""
    card_node = _cards().get(card, {})
    out, seen = [], set()
    for area in areas:
        rows = card_node.get(area)
        if rows is None:
            rows = next((v for k, v in card_node.items() if area in k.split("/")), [])
        for e in rows:
            item, fq, rot = e.get("item", "").strip(), e.get("fq", "-"), rotation_of(e)
            if item and fq in ("o", "u", "-") and (item, rot) not in seen:
                seen.add((item, rot))
                out.append({"item": item, "fq": fq, "rot": rot})
    return out


@lru_cache(maxsize=1)
def _card_tables() -> dict:
    return json.loads((TABLE.parent / "card-tables.json").read_text(encoding="utf-8"))


def populars(card: str, location: str, area_codes: list[str]) -> list[dict]:
    """표시한 영역의 평범반응 목록 [{description, contents}]. Spring RuleChecker.popularEntries와 같은 규칙:
    평범반응의 영역이 반응영역(W 등)이나 표시한 영역 번호 가운데 하나와 같으면 넣는다. W면 카드 전체."""
    out = []
    for p in _card_tables().get(card, {}).get("populars", []):
        if location == "W" or any(a == location or a in area_codes for a in p.get("areas", [])):
            out.append({"description": p.get("description", ""), "contents": p.get("contents", []),
                        "names": p.get("keywords", []) if p.get("nameRequired") else []})
    return out


def find(card: str, areas: list[str], text: str):
    """표 A에서 (영역, 항목, 형태질)을 찾는다. 여러 개 맞으면 가장 긴 항목 이름. 없으면 None."""
    card_node = _cards().get(card, {})
    best = None
    for area in areas:
        entries = card_node.get(area)
        if entries is None:
            entries = next((v for k, v in card_node.items() if area in k.split("/")), [])
        for e in entries:
            head = _head(e.get("item", ""))
            if not head or not _mentions(text, head):
                continue
            if best is None or len(head) > len(_head(best[1])):
                best = (area, e["item"], e.get("fq", "-"))
    return best


def apply(out: dict, card: str, areas: list[str], text: str):
    """표에 있으면 형태질을 표 값으로 바꾼다. 반환: (바꾼 out, 표 적중 정보 또는 None).

    - 형태가 없는 결정인만 있으면(fq none) 건드리지 않는다.
    - 표가 o이고 AI가 +이면 +를 유지한다(+는 o 중에서 정교한 것).
    """
    hit = find(card, areas, text)
    if hit is None:
        return out, None
    if out["det"] and all(base_of(d) in NO_FORM for d in out["det"]):
        return out, hit
    table_fq = hit[2]
    fq = "+" if table_fq == "o" and out["fq"] == "+" else table_fq
    return {**out, "fq": fq}, hit
