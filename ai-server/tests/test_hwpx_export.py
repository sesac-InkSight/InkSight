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
    assert "(그림 없음)" in texts and "(아직 작성되지 않았습니다.)" in texts
