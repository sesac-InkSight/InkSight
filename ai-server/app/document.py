"""불러오기: 문서(docx·hwpx·pdf·txt)에서 글자만 뽑는다. 파일을 그대로 모델에 보내는 것보다 토큰이 덜 들고, 보내기 전에 개인정보를 가릴 수 있다.

표는 한 행을 " | "로 이은 한 줄로 만든다. 그림은 읽지 않는다.
"""
import io
import re
import threading
import zipfile
from xml.etree import ElementTree

import pypdfium2
import pypdfium2.raw as pdfium_c

MAX_CHARS = 30_000  # 반응 기록 한 건보다 넉넉하다. 넘으면 다른 문서로 보고 AI를 부르지 않는다
MAX_XML_BYTES = 20 * 1024 * 1024  # 압축을 풀었을 때의 상한(압축 폭탄 방지)
MAX_PDF_PAGES = 30
_PDFIUM = threading.Lock()  # PDFium은 스레드에 안전하지 않다(extract는 별도 스레드에서 돈다)


class DocumentError(Exception):
    """읽을 수 없는 문서. message는 사용자에게 그대로 보여 줄 수 있는 문장이다."""


def _local(el) -> str:
    return el.tag.rsplit("}", 1)[-1]


def _walk(el, out: list[str]) -> None:
    name = _local(el)
    if name == "Fallback":  # Word는 글상자를 새 방식(Choice)과 옛 방식(Fallback)으로 두 번 적는다
        return
    if name == "t":
        out[-1] += "".join(el.itertext())
    elif name in ("tab", "br", "lineBreak"):
        out[-1] += " "
    elif name == "tr":
        out.append(" | ".join(" ".join(_lines(c)) for c in _cells(el)))
        out.append("")
    else:
        for child in el:
            _walk(child, out)
        if name == "p":
            out.append("")


def _cells(row):
    """행의 칸. Word는 콘텐츠 컨트롤(sdt) 같은 것으로 칸을 한 번 더 감싸기도 해서 안쪽까지 찾는다."""
    for child in row:
        if _local(child) == "tc":
            yield child
        else:
            yield from _cells(child)


def _lines(el) -> list[str]:
    out = [""]
    for child in el:
        _walk(child, out)
    return [line.strip() for line in out if line.strip()]


def _zip_xml(data: bytes, pattern: str) -> str:
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        names = sorted((n for n in z.namelist() if re.fullmatch(pattern, n)),
                       key=lambda n: int("".join(filter(str.isdigit, n)) or 0))
        if not names or sum(z.getinfo(n).file_size for n in names) > MAX_XML_BYTES:
            raise ValueError("본문이 없거나 너무 큼")
        lines = []
        for n in names:
            xml = z.read(n)
            if b"<!DOCTYPE" in xml:  # 문서 파일에는 없는 선언. 엔티티 확장 공격을 막는다
                raise ValueError("DOCTYPE")
            lines += _lines(ElementTree.fromstring(xml))
    return "\n".join(lines)


def _is_scan(page, text: str) -> bool:
    """한글이 없고 그림이 쪽의 절반 이상인 쪽. 빈 쪽이나 작은 로고만 있는 쪽은 아니다.

    shortcut: 스캔한 쪽에 한글 머리말이 글자로 들어 있으면 놓친다. 그런 파일이 있으면 글자 수도 함께 본다
    """
    if re.search("[가-힣]", text):
        return False
    width, height = page.get_size()
    boxes = (o.get_bounds() for o in page.get_objects(filter=[pdfium_c.FPDF_PAGEOBJ_IMAGE]))
    return sum((r - l) * (t - b) for l, b, r, t in boxes) >= width * height / 2


def _pdf(data: bytes) -> str:
    with _PDFIUM:
        pdf = pypdfium2.PdfDocument(data)
        try:
            if len(pdf) > MAX_PDF_PAGES:
                raise DocumentError(f"PDF는 {MAX_PDF_PAGES}쪽까지 불러올 수 있습니다.")
            texts, scans = [], []
            for no, page in enumerate(pdf, 1):
                texts.append(page.get_textpage().get_text_range())
                if _is_scan(page, texts[-1]):
                    scans.append(no)
            text = "\n".join(texts).replace("\r", "")
        finally:
            pdf.close()
    # 글꼴 정보가 없는 PDF는 엉뚱한 글자가 나온다. AI에 보내면 "반응 없음"이 되어 원인을 알 수 없다
    if text.strip() and not re.search("[가-힣]", text):
        raise DocumentError("PDF에서 한글을 읽지 못했습니다. 원본 문서(docx·hwpx)를 올리거나 사진으로 찍어 올려 주세요.")
    # 일부만 읽고 성공하면 빠진 줄 모른다. 전부 스캔이면 글자가 없어 extract가 따로 안내한다
    if scans and text.strip():
        raise DocumentError(f"PDF의 {', '.join(map(str, scans))}쪽은 스캔한 그림이라 읽을 수 없습니다. "
                            "그 쪽을 빼고 올린 뒤, 빠진 쪽은 사진 읽기로 올려 주세요.")
    return text


def _txt(data: bytes) -> str:
    if data.startswith((b"\xff\xfe", b"\xfe\xff")):  # 메모장의 "UTF-16" 저장. 앞의 표시(BOM)로 안다
        return data.decode("utf-16")
    try:
        return data.decode("utf-8-sig")
    except UnicodeDecodeError:
        return data.decode("cp949")  # 윈도우 메모장의 옛 저장 방식


def extract(data: bytes, ext: str) -> str:
    readers = {
        "docx": lambda d: _zip_xml(d, r"word/document\.xml"),
        "hwpx": lambda d: _zip_xml(d, r"Contents/section\d+\.xml"),
        "pdf": _pdf,
        "txt": _txt,
    }
    if ext not in readers:
        raise DocumentError("docx, hwpx, pdf, txt 파일만 불러올 수 있습니다.")
    try:
        text = readers[ext](data).strip()
    except DocumentError:
        raise
    except Exception as e:  # 깨진 파일, 암호 걸린 파일 등 어떤 오류든 같은 안내를 한다
        raise DocumentError("파일을 열지 못했습니다. 손상되었거나 암호가 걸려 있지 않은지 확인해 주세요.") from e
    if not text:
        raise DocumentError("파일에서 글자를 찾지 못했습니다. 스캔해서 그림만 있는 PDF는 사진으로 찍어 올려 주세요.")
    if len(text) > MAX_CHARS:
        raise DocumentError(f"글이 너무 깁니다. {MAX_CHARS:,}자까지 불러올 수 있습니다.")
    return text
