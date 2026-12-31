import base64
import io
import re
import struct
import zipfile
import zlib

from fastapi.testclient import TestClient
from hwpx import HwpxDocument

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


def _png(w, h):
    """검은색 PNG 그림을 base64로."""
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    raw = (b"\x00" + b"\x00\x00\x00" * w) * h
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))
    return base64.b64encode(png).decode()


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
    not_png = base64.b64encode(b"\xff\xd8\xff\xe0" + b"0" * 40).decode()
    bad = ["!!", not_png, _png(0, 10), _png(20, 10)[:24]]
    body = {**PAYLOAD, "report": "",
            "responses": [{"no": 1, "card": "I", "image_b64": _png(20, 10)}]
            + [{"no": n, "card": "II", "image_b64": b} for n, b in enumerate(bad, 2)]}
    r = _client().post("/report/hwpx", json=body)
    assert r.status_code == 200
    texts = _texts(r.content)
    assert texts.count("(그림 없음)") == len(bad) and "아직 작성되지 않음" in texts


def test_picture_keeps_its_shape():
    body = {**PAYLOAD, "responses": [{"no": 1, "card": "I", "image_b64": _png(20, 10)}]}
    r = _client().post("/report/hwpx", json=body)
    pic = HwpxDocument.open(io.BytesIO(r.content)).tables[0].element.find(".//{*}pic")
    size = pic.find("{*}sz")
    assert abs(int(size.get("width")) / int(size.get("height")) - 2) < 0.01


def test_response_table_can_run_onto_next_page():
    body = {**PAYLOAD, "responses": [{"no": n, "card": "I"} for n in range(1, 31)]}
    r = _client().post("/report/hwpx", json=body)
    table = HwpxDocument.open(io.BytesIO(r.content)).tables[0]
    assert table.row_count == 31
    # 한글은 "글자처럼 취급"인 표를 쪽에서 나누지 않아 아래 줄이 종이 밖으로 나간다
    assert not table.treat_as_char
    assert table.element.get("repeatHeader") == "1"


def test_ends_with_logo_and_inksight_note():
    body = {**PAYLOAD, "logo_b64": _png(20, 20)}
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


def _body(data):
    """문서를 위에서부터 읽는다. 표는 한 줄이 한 항목이고 빈 단락은 뺀다."""
    lines = []
    for p in HwpxDocument.open(io.BytesIO(data)).paragraphs:
        for t in p.tables:
            lines += [" | ".join(t.cell(r, c).text for c in range(t.column_count)) for r in range(t.row_count)]
        if not p.tables and p.text.strip():
            lines.append(p.text)
    return lines


def test_body_puts_every_value_in_its_own_place():
    body = {
        "info": "내담자 코드: C-7",
        "draft_note": "※ 작성 중",
        "has_codes": True,
        "responses": [
            {"no": 1, "card": "I", "response": "나비", "inquiry": "날개 모양", "codes": "Wo Fo"},
            {"no": 2, "card": "II", "response": "곰 두 마리", "inquiry": "마주 봐요"},
        ],
        "sections": [
            {"label": "반응영역", "rows": [["Zf", "3"], ["W", "4"], ["D", "5"], ["Dd", "6"]]},
            {"label": "형태질", "head": ["", "FQx", "MQual"], "rows": [["+", "1", "0"], ["o", "2", "4"]],
             "pairs": False},
        ],
        "summary_note": "※ 추가로 볼 것",
        "report": "첫 단락\n\n둘째 단락",
    }
    r = _client().post("/report/hwpx", json=body)
    assert _body(r.content) == [
        "로르샤흐 검사 결과지",
        "내담자 코드: C-7",
        "※ 작성 중",
        "1. 반응과 부호",
        "번호 | 카드 | 표시 위치 | 반응 | 질문 단계 | 부호",
        "1 | I | (그림 없음) | 나비 | 날개 모양 | Wo Fo",
        "2 | II | (그림 없음) | 곰 두 마리 | 마주 봐요 | ",
        "2. 구조적 요약 (주요 값)",
        "반응영역",
        "Zf | 3 | W | 4 | D | 5",
        "Dd | 6 |  |  |  | ",
        "형태질",
        " | FQx | MQual",
        "+ | 1 | 0",
        "o | 2 | 4",
        "※ 추가로 볼 것",
        "3. 해석",
        "첫 단락",
        "둘째 단락",
        "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다.",
        "InkSight",
        "이 보고서는 InkSight에서 작성되었습니다.",
    ]


def test_summary_label_stays_with_its_table():
    data = _client().post("/report/hwpx", json=PAYLOAD).content
    header = zipfile.ZipFile(io.BytesIO(data)).read("Contents/header.xml").decode("utf-8")
    labels = [p for p in HwpxDocument.open(io.BytesIO(data)).paragraphs if p.text in ("반응영역", "형태질")]
    assert len(labels) == 2
    for p in labels:
        para_pr = re.search(rf'<hh:paraPr id="{p.para_pr_id_ref}".*?</hh:paraPr>', header, re.S).group(0)
        assert 'keepWithNext="1"' in para_pr, "소제목만 쪽 끝에 남지 않아야 합니다"
