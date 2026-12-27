import io
import json
import time
import zipfile

import pypdfium2
import pytest
from fastapi.testclient import TestClient

from app.config import load_settings
from app.document import DocumentError, extract
from app.llm import FakeClient
from app.main import create_app
from app.masking import mask_document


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


@pytest.mark.parametrize("encoding", ["utf-8-sig", "cp949", "utf-16"])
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
        def get_size(self):
            return 595, 842

        def get_objects(self, filter):
            return []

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


@pytest.mark.parametrize("text", [
    "이름: 김민수",
    "성명 : 김 민 수",
    "내담자명 | 김민수 | 나이 | 32",
    "수검자: 김민수 (남, 32세)",
    "이름\n김민수",
    "번호 | 이름 | 나이\n1 | 김민수 | 32",
    "검사자: 김민수 / 검사일: 2026-12-26",
])
def test_labelled_names_are_masked(text):
    masked = mask_document(text)
    assert "김민수" not in masked and "김 민 수" not in masked
    assert "[이름]" in masked


def test_found_name_is_masked_everywhere_in_the_document():
    masked = mask_document("성명: 남궁민수\nI | 남궁민수가 본 박쥐\n메모 | 남궁민수, 협조적")
    assert "남궁민수" not in masked
    assert "[이름]가 본 박쥐" in masked


@pytest.mark.parametrize("text", [
    "I | 나비 | 고양이 얼굴",
    "이름 | 나이 | 성별",
    "수검자: 고양이\n검사자: 어디가 그렇게 보였나요?",
    "이름 모를 꽃이에요",
    "수검자: 나비\nI | 나비",
])
def test_responses_are_not_mistaken_for_names(text):
    assert mask_document(text) == text


def test_an_unreadable_document_says_the_model_was_not_called():
    settings = load_settings(provider="fake")
    app = create_app(settings=settings, client=FakeClient(settings), token="")
    r = TestClient(app).post("/import/read?ext=docx", content=b"not a zip")
    assert r.status_code == 422
    assert r.json()["ai_called"] is False


def test_table_cells_wrapped_in_a_content_control_are_not_lost():
    cell = "<w:tc><w:p><w:r><w:t>{}</w:t></w:r></w:p></w:tc>"
    wrapped = "<w:sdt><w:sdtPr/><w:sdtContent>{}</w:sdtContent></w:sdt>"
    xml = ('<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:tbl><w:tr>'
           + cell.format("I") + wrapped.format(cell.format("박쥐"))
           + "<w:customXml>" + wrapped.format(cell.format("날개가 있어요")) + "</w:customXml>"
           + "</w:tr></w:tbl></w:body></w:document>")
    assert extract(zipped(**{"word/document.xml": xml}), "docx") == "I | 박쥐 | 날개가 있어요"


@pytest.mark.parametrize("image_width, refused", [(595, True), (100, False)])
def test_pdf_with_a_scanned_page_among_text_pages_is_refused(monkeypatch, image_width, refused):
    pdf = pypdfium2.PdfDocument.new()
    pdf.new_page(595, 842)
    page = pdf.new_page(595, 842)  # 둘째 쪽: 글자 없이 그림만(넓으면 스캔, 좁으면 로고)
    image = pypdfium2.PdfImage.new(pdf)
    image.set_bitmap(pypdfium2.PdfBitmap.new_native(10, 10, pypdfium2.raw.FPDFBitmap_BGR))
    image.set_matrix(pypdfium2.PdfMatrix().scale(image_width, 842))
    page.insert_obj(image)
    page.gen_content()
    buf = io.BytesIO()
    pdf.save(buf)
    texts = iter(["I | 박쥐", ""])  # 한글 글꼴을 넣지 않아도 되게 읽은 글만 바꾼다
    monkeypatch.setattr(pypdfium2.PdfTextPage, "get_text_range", lambda self: next(texts))

    if refused:
        with pytest.raises(DocumentError, match="2쪽은 스캔"):
            extract(buf.getvalue(), "pdf")
    else:
        assert extract(buf.getvalue(), "pdf") == "I | 박쥐"


def test_a_text_box_is_read_once():
    box = "<w:txbxContent><w:p><w:r><w:t>나비</w:t></w:r></w:p></w:txbxContent>"
    xml = ('<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" '
           'xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"><w:body><w:p><w:r><mc:AlternateContent>'
           f'<mc:Choice Requires="wps">{box}</mc:Choice><mc:Fallback>{box}</mc:Fallback>'
           "</mc:AlternateContent></w:r></w:p></w:body></w:document>")
    assert extract(zipped(**{"word/document.xml": xml}), "docx") == "나비"


def test_masking_a_long_run_of_letters_is_quick():
    start = time.monotonic()
    assert mask_document("a" * 30_000 + " kim@example.com") == "a" * 30_000 + " [연락처]"
    assert time.monotonic() - start < 1
