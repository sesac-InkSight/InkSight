"""v4: 형태질 표 항목 고르기, 확인 필요 칸·대안."""
from app.coding import apply_fq_table, user_message
from app.schemas import FqEntry, Location, SuggestRequest
from app.symbols import output_schema, validate_output


def req(table):
    return SuggestRequest(exam_id=1, response_no=1, card_no=5, response="박쥐", reason="날개가 있어요",
                          location=Location(code="W", space_candidate=False, uncertain=False),
                          fq_table=[FqEntry(**e) for e in table])


TABLE = [{"item": "박쥐", "fq": "o"}, {"item": "날개(들)", "fq": "u"}, {"item": "가위", "fq": "-"}]


def out(**kw):
    base = {"dq": "o", "det": ["F"], "fq": "u", "pair": False, "cont": ["A"], "p": True, "z": "none",
            "sp": [], "s": False, "evidence": "", "confidence": 0.8, "fq_item": "박쥐"}
    return {**base, **kw}


def test_table_fq_replaces_model_fq():
    r = apply_fq_table(out(), req(TABLE))
    assert r["fq"] == "o" and r["fq_source"] == "table" and r["fq_ai"] == "u"


def test_plus_kept_when_table_says_o():
    assert apply_fq_table(out(fq="+"), req(TABLE))["fq"] == "+"


def test_item_matching_ignores_spaces_and_unknown_item_dropped():
    assert apply_fq_table(out(fq_item="날개 (들)"), req(TABLE))["fq"] == "u"
    r = apply_fq_table(out(fq_item="고래"), req(TABLE))
    assert r["fq_item"] is None and r["fq"] == "u" and r["fq_source"] == "ai"


def test_unknown_item_marks_fq_for_review():
    # 항목을 골랐다고 생각한 모델은 fq에 임시로 o를 쓴다. 그 값이 그대로 남으므로 사람이 보게 한다
    r = apply_fq_table(out(fq_item="고래", fq="o", uncertain=["dq", "det", "cont"]), req(TABLE))
    assert r["fq"] == "o" and r["uncertain"] == ["fq", "dq", "det"]  # Spring은 3개까지만 받는다
    assert apply_fq_table(out(fq_item="고래", fq="o", uncertain=["fq"]), req(TABLE))["uncertain"] == ["fq"]


def test_no_review_mark_when_item_matches_or_is_empty_or_formless():
    assert apply_fq_table(out(uncertain=[]), req(TABLE))["uncertain"] == []
    assert apply_fq_table(out(fq_item=None, uncertain=[]), req(TABLE))["uncertain"] == []
    assert apply_fq_table(out(fq_item="고래", det=["C"], fq="none", uncertain=[]), req(TABLE))["uncertain"] == []


def test_formless_answer_not_touched():
    r = apply_fq_table(out(det=["C"], fq="none"), req(TABLE))
    assert r["fq"] == "none" and r["fq_source"] == "ai"


def test_user_message_shows_item_names_not_values():
    msg = user_message(req(TABLE), "박쥐", "날개", show_fq_table=True)
    assert "박쥐 / 날개(들) / 가위" in msg and " o" not in msg.split("형태질 표 항목")[1]
    assert "형태질 표 항목" not in user_message(req(TABLE), "박쥐", "날개")


def test_schema_order_and_hints():
    sc = output_schema(True, True, True)
    keys = list(sc["properties"])
    assert keys[0] == "evidence" and keys.index("fq_item") == keys.index("fq") - 1
    assert keys[-3:] == ["uncertain", "alternatives", "confidence"] and sc["required"] == keys
    assert output_schema(True) == output_schema(True, False, False)


def test_validate_hints_are_cleaned_not_retried():
    data = {**out(), "uncertain": ["det", "det", "bogus", "fq", "sp", "z"],
            "alternatives": [{"field": "det", "value": " CF "}, {"field": "det", "value": "C"}, {"field": "x", "value": "1"},
                             "bad"]}
    v = validate_output(data, fq_table=True, review_hints=True)
    assert v["uncertain"] == ["det", "fq", "sp"]
    assert v["alternatives"] == [{"field": "det", "value": "CF"}]
    assert validate_output({**out(), "fq_item": "  "}, fq_table=True)["fq_item"] is None
