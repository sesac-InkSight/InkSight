"""12-12 프로그램 규칙 고침: 형태질 표 방향 우선(모든 버전), 평범반응 표 판정."""
from app.coding import apply_fq_table, apply_popular_table
from app.schemas import FqEntry, Location, PopularEntry, SuggestRequest


def req(rotation=None, table=(), pops=None):
    kw = {"populars": list(pops)} if pops is not None else {}
    return SuggestRequest(exam_id=1, response_no=1, card_no=2, response="강아지", reason="수: 머리를 맞대고 있어요",
                          location=Location(code="D", area_codes=["D1"], space_candidate=False, uncertain=False),
                          rotation=rotation, fq_table=list(table), **kw)


def out(**kw):
    base = {"dq": "o", "det": ["FMa"], "fq": "u", "pair": True, "cont": ["A"], "p": False, "z": "none",
            "sp": [], "s": False, "evidence": "", "confidence": 0.8, "fq_item": "개"}
    return {**base, **kw}


# 표에 거꾸로 본 줄이 먼저 나와도, 바로 본 반응에는 방향 표시 없는 줄을 쓴다
DOG = [FqEntry(item="개", fq="u", rot="v"), FqEntry(item="개", fq="o")]


def test_fq_table_prefers_upright_entry_without_v5_option():
    assert apply_fq_table(out(), req(table=DOG))["fq"] == "o"


def test_fq_table_uses_rotated_entry_when_card_rotated():
    assert apply_fq_table(out(), req(rotation="v", table=DOG))["fq"] == "u"


POPS = [PopularEntry(description="D1 동물", contents=["A", "(A)"])]


def test_popular_from_table_and_content():
    o = apply_popular_table(out(cont=["A", "Ls"]), req(pops=POPS))
    assert o["p"] is True and o["p_source"] == "table" and o["p_item"] == "D1 동물" and o["p_ai"] is False
    o = apply_popular_table(out(cont=["H"], p=True), req(pops=POPS))
    assert o["p"] is False and o["p_ai"] is True


def test_popular_empty_list_means_not_popular():
    assert apply_popular_table(out(p=True), req(pops=[]))["p"] is False


def test_popular_left_to_model_when_list_not_sent():
    o = apply_popular_table(out(p=True), req())
    assert o["p"] is True and "p_source" not in o


BAT = [PopularEntry(description="W를 박쥐 또는 나비로", contents=["A"], names=["박쥐", "나비"])]


def test_named_popular_needs_its_name():
    # 12-12 결과지: 카드 I 랍스타(A)가 내용만 보고 P가 됐다. 이름이 정해진 평범반응은 이름이 있어야 P
    lobster = req(pops=BAT).model_copy(update={"response": "랍스타", "reason": "수: 눈, 집게발, 꼬리"})
    assert apply_popular_table(out(cont=["A"], fq_item=""), lobster)["p"] is False
    butterfly = req(pops=BAT).model_copy(update={"response": "나비", "reason": "수: 날개, 몸"})
    assert apply_popular_table(out(cont=["A"], fq_item=""), butterfly)["p"] is True


def test_one_letter_name_only_as_word():
    crab = [PopularEntry(description="D1 거미 또는 게", contents=["A"], names=["거미", "게"])]
    lobster = req(pops=crab).model_copy(update={"response": "바닷가재", "reason": "수: 집게발"})
    assert apply_popular_table(out(cont=["A"], fq_item=""), lobster)["p"] is False
    real = req(pops=crab).model_copy(update={"response": "게 같아요", "reason": ""})
    assert apply_popular_table(out(cont=["A"], fq_item=""), real)["p"] is True
