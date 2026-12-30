"""v5: 결정인 단서, 평범반응 목록, 방향에 맞는 형태질 표 항목, 영역 판정 메모."""
from pathlib import Path

from app import cues
from app.coding import apply_fq_table, apply_popular, norm_rotation, user_message, visible_fq_table
from app.prompts import load_prompt
from app.schemas import FqEntry, Location, PopularEntry, SuggestRequest
from app.symbols import output_schema, validate_output

ROOT = Path(__file__).resolve().parents[1]
V4 = load_prompt(ROOT / "prompts", ROOT.parent / "private-data", 4)
V5 = load_prompt(ROOT / "prompts", ROOT.parent / "private-data", 5)


def req(rotation=None, table=(), pops=(), notes=()):
    return SuggestRequest(exam_id=1, response_no=1, card_no=2, response="새", reason="수: 날개를 펴고 있어요",
                          location=Location(code="D", area_codes=["D2"], space_candidate=False, uncertain=False),
                          rotation=rotation, fq_table=list(table), populars=list(pops), location_notes=list(notes))


def out(**kw):
    base = {"dq": "o", "det": ["FMa"], "fq": "o", "pair": False, "cont": ["A"], "p": False, "z": "none",
            "sp": [], "s": False, "evidence": "", "confidence": 0.8}
    return {**base, **kw}


TABLE = [FqEntry(item="새", fq="o"), FqEntry(item="새", fq="u", rot=">"), FqEntry(item="괴물", fq="u", rot="v")]


def test_cues_skip_examiner_words():
    text = cues.testee_text("나비", "검: 색 때문인가요?\n수: 아니요, 모양이 그래요")
    assert "색 때문" not in text and "모양이 그래요" in text
    assert cues.find("II", "나비", "검: 색 때문인가요?\n수: 아니요, 모양이 그래요") == []


def test_cues_mark_location_words():
    found = dict(cues.find("II", "얼굴", "수: 빨간 부분이 눈이에요"))
    assert any("위치를 가리킨" in h for h in found["유채색(FC·CF·C·Cn 후보)"])
    found = dict(cues.find("II", "피", "수: 빨간 색이라 피 같아요"))
    assert all("위치를 가리킨" not in h for h in found["유채색(FC·CF·C·Cn 후보)"])


def test_cues_color_on_achromatic_card_is_cp_candidate():
    labels = [label for label, _ in cues.find("V", "나비", "수: 예쁜 보라색 나비요")]
    assert labels == ["유채색 이름(무채색 카드라 CP 후보)"]


def test_rotation_filters_table():
    assert norm_rotation("∨") == "v" and norm_rotation("∧") is None and norm_rotation("<") == "<"
    upright = visible_fq_table(req(table=TABLE))
    assert [(e.item, e.rot) for e in upright] == [("새", None)]
    sideways = visible_fq_table(req(">", table=TABLE))
    assert [(e.item, e.rot) for e in sideways] == [("새", None), ("새", ">")]


def test_rotated_only_entries_are_excluded_without_fq_rotation_option():
    v7 = load_prompt(ROOT / "prompts", ROOT.parent / "private-data", 7)
    assert not v7.fq_rotation
    assert "괴물" not in user_message(req(table=TABLE), "새", None, True, v7)
    assert "괴물" in user_message(req("v", table=TABLE), "새", None, True, v7)
    r = apply_fq_table(out(fq_item="괴물", fq="-"), req(table=TABLE))
    assert r["fq_item"] is None and r["fq"] == "-"


def test_same_name_prefers_card_rotation():
    assert apply_fq_table(out(fq_item="새"), req(">", table=TABLE))["fq"] == "u"
    assert apply_fq_table(out(fq_item="새"), req(None, table=TABLE))["fq"] == "o"
    # 바로 본 카드에서 거꾸로 전용 항목을 골랐으면 표에 없는 것으로 본다
    r = apply_fq_table(out(fq_item="괴물", fq="-"), req(None, table=TABLE))
    assert r["fq_item"] is None and r["fq"] == "-"


def test_popular_from_list_number():
    pops = [PopularEntry(description="D1을 동물로 지각한 반응", contents=["A"])]
    r = apply_popular(out(p_item="P1", p=False), req(pops=pops))
    assert r["p"] is True and r["p_item"].startswith("D1") and r["p_source"] == "list" and r["p_ai"] is False
    assert apply_popular(out(p_item="P2", p=True), req(pops=pops))["p"] is False
    assert apply_popular(out(p_item="", p=True), req())["p"] is False


def test_v5_message_sections_and_v4_unchanged():
    r = req(">", table=TABLE, pops=[PopularEntry(description="D1을 동물로 지각한 반응")],
            notes=["1번 표시: D2 경계에 걸쳐 있음"])
    msg = user_message(r, r.response, r.reason, True, V5)
    for part in ("방향: 오른쪽으로 돌림 >", "영역 판정 메모", "결정인 단서", "평범반응 목록", "P1: D1을 동물로"):
        assert part in msg
    assert "괴물" not in msg  # 거꾸로 전용 항목은 옆으로 돌린 카드에 보이지 않는다
    old = user_message(r, r.response, r.reason, True, V4)
    assert old == user_message(r, r.response, r.reason, True)
    assert "결정인 단서" not in old and "평범반응" not in old


def test_schema_and_validate_p_item():
    props = list(output_schema(True, True, True, True)["properties"])
    assert props.index("p_item") == props.index("p") - 1
    assert props.index("fq_item") == props.index("fq") - 1
    assert "p_item" not in output_schema(True, True, True)["properties"]
    v = validate_output(out(p_item="  P1 ", fq_item="새", uncertain=[], alternatives=[]), True, True, True)
    assert v["p_item"] == "P1"
