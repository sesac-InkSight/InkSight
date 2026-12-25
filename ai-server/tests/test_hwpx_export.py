import base64
import io
import re
import zipfile

from fastapi.testclient import TestClient
from hwpx import HwpxDocument
from PIL import Image

from app.main import create_app

PAYLOAD = {
    "info": "내담자 코드: A-1",
    "draft_note": "※ 작성 중",
    "has_codes": True,
    "responses": [{"no": 1, "card": "I", "response": "박쥐", "inquiry": "날개", "codes": "Wo FC"}],
    "sections": [
        {"label": "반응영역", "rows": [["W", "3"], ["D", "4"]]},
        {"label": "형태질", "head": ["", "FQx"], "rows": [["o", "5"]], "pairs": False},
    ],
    "report": "첫 줄\n둘째 줄",
}


def _client():
    return TestClient(create_app(token=""))


def _texts(data):
    HwpxDocument.open(io.BytesIO(data))  # 다시 열려야 한다
    xml = zipfile.ZipFile(io.BytesIO(data)).read("Contents/section0.xml").decode("utf-8")
    return re.findall(r"<hp:t>([^<]*)</hp:t>", xml)


def test_hwpx_has_every_part():
    r = _client().post("/report/hwpx", json=PAYLOAD)
    assert r.status_code == 200
    assert r.headers["content-type"] == "application/vnd.hancom.hwpx"
    texts = _texts(r.content)
    for want in ["로르샤흐 검사 결과지", "1. 반응과 부호", "박쥐", "Wo FC", "2. 구조적 요약 (주요 값)", "형태질",
                 "3. 해석", "둘째 줄"]:
        assert want in texts


def test_bad_image_falls_back_and_empty_report_has_placeholder():
    buf = io.BytesIO()
    Image.new("RGB", (20, 10)).save(buf, "PNG")
    good = base64.b64encode(buf.getvalue()).decode()
    body = {**PAYLOAD, "report": "",
            "responses": [{"no": 1, "card": "I", "image_b64": good}, {"no": 2, "card": "II", "image_b64": "!!"}]}
    r = _client().post("/report/hwpx", json=body)
    assert r.status_code == 200
    texts = _texts(r.content)
    assert "(그림 없음)" in texts and "아직 작성되지 않음" in texts


def test_response_table_can_run_onto_next_page():
    body = {**PAYLOAD, "responses": [{"no": n, "card": "I"} for n in range(1, 31)]}
    r = _client().post("/report/hwpx", json=body)
    table = HwpxDocument.open(io.BytesIO(r.content)).tables[0]
    assert table.row_count == 31
    # 한글은 "글자처럼 취급"인 표를 쪽에서 나누지 않아 아래 줄이 종이 밖으로 나간다
    assert not table.treat_as_char
    assert table.element.get("repeatHeader") == "1"


def test_ends_with_logo_and_inksight_note():
    buf = io.BytesIO()
    Image.new("RGB", (20, 20)).save(buf, "PNG")
    body = {**PAYLOAD, "logo_b64": base64.b64encode(buf.getvalue()).decode()}
    r = _client().post("/report/hwpx", json=body)
    logo, name, note = HwpxDocument.open(io.BytesIO(r.content)).paragraphs[-3:]
    assert logo.element.find(".//{*}pic") is not None
    assert name.text == "InkSight"
    assert note.text == "이 보고서는 InkSight에서 작성되었습니다."


def test_unwritten_parts_say_so_like_word():
    r = _client().post("/report/hwpx", json={"info": "i"})
    doc = HwpxDocument.open(io.BytesIO(r.content))
    texts = [p.text for p in doc.paragraphs]
    for heading in ("1. 반응과 부호", "2. 구조적 요약 (주요 값)", "3. 해석"):
        assert texts[texts.index(heading) + 1] == "아직 작성되지 않음"
    assert not doc.tables, "반응이 없으면 머리줄만 있는 표를 만들지 않는다"
