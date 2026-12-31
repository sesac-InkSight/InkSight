"""결과지를 HWPX(한글) 파일로 만든다. 구조는 Spring의 DocxExporter 와 같다.

Spring 이 요약 값 풀이(summaryText 등)를 끝낸 문자열 표를 보내면, 여기서는 그리기만 한다.
"""
import base64
import io
import logging
import struct
import threading

from hwpx import HwpxDocument
from hwpx._document.media import add_image
from pydantic import BaseModel, Field

log = logging.getLogger("inksight")

MM = 7200 / 25.4  # 1mm 의 HWPUNIT(1/7200 인치)
PAGE_W, PAGE_H = round(210 * MM), round(297 * MM)
MARGIN = round(20 * MM)
CONTENT_W = PAGE_W - 2 * MARGIN
DEFAULT_FONT = "맑은 고딕"
NOT_YET = "아직 작성되지 않음"  # DocxExporter 와 같은 문구
DISCLAIMER = "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다."


class HwpxResponse(BaseModel):
    no: int
    card: str
    image_b64: str | None = Field(None, max_length=14_000_000, description="표시 위치 그림(PNG). 없으면 안내 문구")
    response: str = ""
    inquiry: str = ""
    codes: str = ""


class HwpxSection(BaseModel):
    label: str
    head: list[str] = Field(default_factory=list, description="있으면 첫 줄을 머리줄(회색)로 그린다")
    rows: list[list[str]] = Field(default_factory=list)
    pairs: bool = Field(True, description="True 면 rows 가 [항목, 값] 목록이라 한 줄에 3쌍씩 편다")


class HwpxRequest(BaseModel):
    title: str = "로르샤흐 검사 결과지"
    info: str
    draft_note: str | None = None
    has_codes: bool = False
    responses: list[HwpxResponse] = Field(default_factory=list, max_length=500)
    sections: list[HwpxSection] = Field(default_factory=list, max_length=50)
    summary_note: str | None = None
    report: str = ""
    font: str = DEFAULT_FONT
    logo_b64: str | None = Field(None, max_length=1_000_000, description="맨 끝 로고(PNG)")


# python-hwpx는 여러 스레드에서 동시에 돌리면 깨진다(HwpxSecurityError). 한 번에 하나만 만든다
_BUILD_LOCK = threading.Lock()


def build(req: HwpxRequest) -> bytes:
    with _BUILD_LOCK:
        return _build(req)


def _build(req: HwpxRequest) -> bytes:
    doc = HwpxDocument.new()
    doc.page.set_size(width=PAGE_W, height=PAGE_H)
    doc.page.set_margins(left=MARGIN, right=MARGIN, top=round(20 * MM), bottom=round(20 * MM))
    st = doc.styles

    def run(size, bold=False):
        return st.ensure_run(font=req.font, size=size, bold=bold)

    def para(align="LEFT", spacing=150, keep=False):
        return st.ensure_paragraph_format(alignment=align, line_spacing=spacing,
                                          break_setting={"keep_with_next": True} if keep else None)

    def text(s, size=11, bold=False, align="LEFT", spacing=150, keep=False):
        doc.add_paragraph(s, para_pr_id_ref=para(align, spacing, keep), char_pr_id_ref=run(size, bold))

    def table(rows, cols, weights, head=False):
        t = doc.add_table(rows, cols, width=CONTENT_W, header_rows=1 if head else None)
        t.set_column_widths(weights)
        t.set_borders()
        t.set_in_margins(left=200, right=200, top=60, bottom=60)
        return t

    def cell(t, r, c, s, size=9, bold=False):
        t.set_cell_text(r, c, s)
        p = t.cell(r, c).paragraphs[0]
        p.para_pr_id_ref = para("LEFT", 100)
        for rn in p.runs:
            rn.char_pr_id_ref = run(size, bold)

    text(req.title, 18, True, "CENTER")
    text(req.info, 10, align="CENTER")
    if req.draft_note:
        text(req.draft_note, 9)

    text("1. 반응과 부호", 13, True)
    if not req.responses:
        text(NOT_YET, 10)
    else:
        weights = [6, 6, 24, 18, 27, 19] if req.has_codes else [7, 7, 26, 22, 38]
        heads = ["번호", "카드", "표시 위치", "반응", "질문 단계"] + (["부호"] if req.has_codes else [])
        t = table(len(req.responses) + 1, len(heads), weights, head=True)
        t.treat_as_char = False  # 한글은 "글자처럼 취급"인 표를 쪽에서 나누지 않는다
        for c, h in enumerate(heads):
            cell(t, 0, c, h, bold=True)
            t.set_cell_shading(0, c, "#F2F2F2")
        for i, r in enumerate(req.responses, start=1):
            vals = [str(r.no), r.card, "", r.response, r.inquiry] + ([r.codes] if req.has_codes else [])
            for c, v in enumerate(vals):
                cell(t, i, c, v)
            if r.image_b64:
                _picture(doc, t, i, 2, r.image_b64)
            else:
                cell(t, i, 2, "(그림 없음)")

    text("2. 구조적 요약 (주요 값)", 13, True)
    if not req.sections and not req.summary_note:
        text(NOT_YET, 10)
    for sec in req.sections:
        text(sec.label, 10, True, spacing=120, keep=True)  # 소제목만 쪽 끝에 남지 않게
        if sec.pairs:
            _pairs(sec.rows, table, cell)
        elif sec.rows:
            n = len(sec.rows) + (1 if sec.head else 0)
            cols = max(len(r) for r in sec.rows + [sec.head])
            tb = table(n, cols, [25] + [75 / max(cols - 1, 1)] * (cols - 1), head=bool(sec.head))
            off = 0
            if sec.head:
                for c, h in enumerate(sec.head):
                    cell(tb, 0, c, h, bold=True)
                    tb.set_cell_shading(0, c, "#F2F2F2")
                off = 1
            for r, row in enumerate(sec.rows):
                for c, v in enumerate(row):
                    cell(tb, r + off, c, v, bold=c == 0)
    if req.summary_note:
        text(req.summary_note, 9)

    text("3. 해석", 13, True)
    lines = [ln for ln in req.report.splitlines() if ln.strip()]
    for ln in lines:
        text(ln)
    if not lines:
        text(NOT_YET, 10)
    text(DISCLAIMER, 9)
    _signature(doc, req)

    doc.page.set_page_number(target="footer", alignment="CENTER")
    return doc.to_bytes()


def _signature(doc, req):
    """문서 맨 끝: 가는 선 아래에 로고, "InkSight", 작성 안내를 가운데에(DocxExporter.signature 와 같다)."""
    st = doc.styles

    def add(s, size, color=None, bold=False, spacing=150, **para):
        return doc.add_paragraph(
            s, para_pr_id_ref=st.ensure_paragraph_format(alignment="CENTER", line_spacing=spacing, **para),
            char_pr_id_ref=st.ensure_run(font=req.font, size=size, color=color, bold=bold))

    keep = {"keep_with_next": True}  # 로고와 문구가 쪽을 가르며 떨어지지 않게
    line = st.ensure_border_fill(active_borders=["top"], border_color="#000000")
    logo = add("", 9, spacing=100, border={"borderFillIDRef": line}, break_setting=keep, margins={"prev": 2400})
    if req.logo_b64:
        try:
            item = add_image(doc, base64.b64decode(req.logo_b64, validate=True), "png")
            logo.add_picture(str(item), width=round(12 * MM), height=round(12 * MM))
        except Exception:
            log.warning("결과지 로고를 넣지 못했습니다")
    name = add("Ink", 13, break_setting=keep)
    # 화면 로고처럼 "Sight"만 강조색(보라)
    name.add_run("Sight", char_pr_id_ref=st.ensure_run(font=req.font, size=13, color="#4F46E5", bold=True))
    add("이 보고서는 InkSight에서 작성되었습니다.", 9, color="#667085")


def _pairs(rows, table, cell):
    """(항목, 값)을 한 줄에 3쌍씩."""
    if not rows:
        return
    per = 3
    t = table((len(rows) + per - 1) // per, per * 2, [18, 15, 18, 15, 18, 16])
    for i, (k, v) in enumerate(rows):
        cell(t, i // per, i % per * 2, k, bold=True)
        cell(t, i // per, i % per * 2 + 1, v)


def _png_size(data):
    """PNG 앞부분에 적힌 가로·세로(픽셀). PNG가 아니거나 크기가 0이면 ValueError."""
    if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
        raise ValueError("PNG가 아닙니다")
    w, h = struct.unpack(">II", data[16:24])
    if not w or not h:
        raise ValueError("그림 크기가 0입니다")
    return w, h


def _picture(doc, t, r, c, b64):
    # shortcut: add_image 는 python-hwpx 의 내부 함수다(칸 안 그림의 공개 방법이 없다). 버전을 올릴 때 다시 확인한다
    try:
        data = base64.b64decode(b64, validate=True)
        w, h = _png_size(data)
        width = round(36 * MM)
        item = add_image(doc, data, "png")
        t.cell(r, c).paragraphs[0].add_picture(str(item), width=width, height=round(width * h / w))
    except Exception:
        log.warning("결과지 그림을 넣지 못했습니다: 행 %s", r)
        t.set_cell_text(r, c, "(그림 없음)")
