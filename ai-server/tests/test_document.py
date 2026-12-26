import io
import json
import zipfile

import pytest
from fastapi.testclient import TestClient

from app.config import load_settings
from app.document import DocumentError, extract
from app.llm import FakeClient
from app.main import create_app


def zipped(**files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, body in files.items():
            z.writestr(name.replace("__", "/").replace("_xml", ".xml"), body)
    return buf.getvalue()


def docx():
    cell = lambda t: f"<w:tc><w:p><w:r><w:t>{t}</w:t></w:r></w:p></w:tc>"
    return zipped(word__document_xml=(
        '<w:document xmlns:w="w"><w:body><w:p><w:r><w:t>기록지</w:t></w:r></w:p>'
        f"<w:tbl><w:tr>{cell('I')}{cell('박쥐')}{cell('날개')}</w:tr></w:tbl></w:body></w:document>"))


def hwpx():
    # hwpx는 표가 문단 안에 들어 있다
    cell = lambda t: f"<hp:tc><hp:subList><hp:p><hp:run><hp:t>{t}</hp:t></hp:run></hp:p></hp:subList></hp:tc>"
    return zipped(Contents__section0_xml=(
        '<hs:sec xmlns:hs="s" xmlns:hp="p"><hp:p><hp:run><hp:t>기록지</hp:t></hp:run></hp:p>'
        f"<hp:p><hp:run><hp:tbl><hp:tr>{cell('I')}{cell('박쥐')}{cell('날개')}</hp:tr></hp:tbl></hp:run></hp:p></hs:sec>"))


@pytest.mark.parametrize("ext, data", [("docx", docx()), ("hwpx", hwpx())])
def test_table_rows_stay_on_one_line(ext, data):
    assert extract(data, ext) == "기록지\nI | 박쥐 | 날개"


@pytest.mark.parametrize("encoding", ["utf-8-sig", "cp949"])
def test_txt_reads_korean_encodings(encoding):
    assert extract("카드 I 박쥐".encode(encoding), "txt") == "카드 I 박쥐"


@pytest.mark.parametrize("ext, data", [
    ("docx", b"not a zip"),
    ("pdf", b"not a pdf"),
    ("txt", b"   "),
    ("hwp", b"x"),
    ("docx", zipped(word__document_xml='<!DOCTYPE a [<!ENTITY x "y">]><a/>')),
    ("txt", ("가" * 30001).encode()),
])
def test_unreadable_documents_are_refused_with_a_reason(ext, data):
    with pytest.raises(DocumentError) as e:
        extract(data, ext)
    assert str(e.value)


def test_import_masks_personal_data_before_the_model_sees_it():
    llm = FakeClient(load_settings(provider="fake"))
    seen = {}

    async def read_image(jpeg, prompt):
        seen["jpeg"], seen["prompt"] = jpeg, prompt
        llm.script = [{"cards": []}]
        return await FakeClient.read_image(llm, jpeg, prompt)

    llm.read_image = read_image
    client = TestClient(create_app(settings=load_settings(provider="fake"), client=llm, token=""))

    r = client.post("/import/read?ext=txt", content="연락처 010-1234-5678\nI | 박쥐".encode())

    assert r.status_code == 200
    assert json.loads(r.json()["raw_text"]) == {"cards": []}
    assert seen["jpeg"] is None
    assert "I | 박쥐" in seen["prompt"] and "010-1234-5678" not in seen["prompt"]
    assert client.post("/import/read?ext=hwp", content=b"x").status_code == 422


def test_pdf_without_readable_korean_is_refused(monkeypatch):
    class Page:
        def get_textpage(self):
            return self

        def get_text_range(self):
            return "\u08a5\u0730 \u06fd"

    class Pdf(list):
        def close(self):
            pass

    monkeypatch.setattr("app.document.pypdfium2.PdfDocument", lambda data: Pdf([Page()]))
    with pytest.raises(DocumentError, match="한글"):
        extract(b"%PDF", "pdf")
