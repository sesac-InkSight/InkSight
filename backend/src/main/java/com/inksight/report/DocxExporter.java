package com.inksight.report;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamState;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.springframework.stereotype.Component;

/**
 * 검사를 Word(.docx)로 만든다. 어느 단계에서든 내려받을 수 있고, 아직 없는 부분은 "아직 작성되지 않음"으로 적는다.
 */
@Component
public class DocxExporter {
    private static final String FONT = "맑은 고딕";
    private static final int PAGE_WIDTH = 11906; // A4 너비(twip, 1/20pt)
    private static final int MARGIN = 1134; // 2cm
    private static final int CONTENT_WIDTH = PAGE_WIDTH - 2 * MARGIN;
    private static final String NOT_YET = "아직 작성되지 않음";

    public byte[] export(ExamDocument doc) {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            a4Page(d);
            defaultFont(d);
            XWPFParagraph title = d.createParagraph();
            title.setAlignment(ParagraphAlignment.CENTER);
            run(title, "로르샤흐 검사 결과지", 18, true);

            XWPFParagraph info = d.createParagraph();
            run(info, "내담자 코드: " + doc.getClientCode()
                    + (doc.getClientName() == null ? "" : "    내담자: " + doc.getClientName())
                    + "    검사일: " + doc.getExamDate()
                    + "    진행 단계: " + doc.getState().getLabel(), 10, false);
            if (doc.getState() != ExamState.COMPLETE) {
                run(d.createParagraph(), "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.", 9, false);
            }

            heading(d, "1. 반응과 부호");
            if (doc.getResponses().isEmpty()) {
                run(d.createParagraph(), NOT_YET, 10, false);
            } else {
                XWPFTable codes = d.createTable(doc.getResponses().size() + 1, 5);
                fullWidth(codes, 7, 7, 28, 38, 20);
                cell(codes, 0, 0, "번호", true);
                cell(codes, 0, 1, "카드", true);
                cell(codes, 0, 2, "반응", true);
                cell(codes, 0, 3, "질문 단계", true);
                cell(codes, 0, 4, "부호", true);
                for (int i = 0; i < doc.getResponses().size(); i++) {
                    ExamDocument.Response r = doc.getResponses().get(i);
                    cell(codes, i + 1, 0, String.valueOf(r.getNo()), false);
                    cell(codes, i + 1, 1, r.getCard(), false);
                    cell(codes, i + 1, 2, r.getResponse(), false);
                    cell(codes, i + 1, 3, r.getInquiry(), false);
                    cell(codes, i + 1, 4, codeText(r.getCoding()), false);
                }
            }

            heading(d, "2. 구조적 요약 (주요 값)");
            Map<String, Object> summary = doc.getSummary() == null ? Map.of() : ReportService.effectiveSummary(doc);
            List<Map.Entry<String, Object>> rows = new ArrayList<>();
            for (Map.Entry<String, Object> e : summary.entrySet()) {
                if (!(e.getValue() instanceof Map) && !(e.getValue() instanceof List)) {
                    rows.add(e);
                }
            }
            int perRow = 3;
            int lines = (rows.size() + perRow - 1) / perRow;
            if (lines > 0) {
                XWPFTable t = d.createTable(lines, perRow * 2);
                fullWidth(t, 18, 15, 18, 15, 18, 16);
                for (int i = 0; i < rows.size(); i++) {
                    cell(t, i / perRow, (i % perRow) * 2, rows.get(i).getKey(), true);
                    cell(t, i / perRow, (i % perRow) * 2 + 1, String.valueOf(rows.get(i).getValue()), false);
                }
            } else {
                run(d.createParagraph(), NOT_YET, 10, false);
            }

            heading(d, "3. 해석");
            String text = doc.getReport() == null ? null : doc.getReport().getText();
            if (text == null || text.isBlank()) {
                run(d.createParagraph(), NOT_YET, 10, false);
            } else {
                for (String para : text.split("\\n+")) {
                    run(d.createParagraph(), para, 11, false);
                }
            }
            XWPFParagraph note = d.createParagraph();
            run(note, "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다.", 9, false);

            d.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 확정된 부호, 없으면 AI 제안(확정 전), 둘 다 없으면 빈칸 */
    private static String codeText(ExamDocument.Coding c) {
        if (c == null) {
            return "";
        }
        if (c.isConfirmed() && c.getCode() != null) {
            return c.getCode();
        }
        String draft = c.getCode() != null ? c.getCode() : c.getAiCode();
        return draft == null || draft.isBlank() ? "" : draft + " (확정 전)";
    }

    private static void heading(XWPFDocument d, String text) {
        XWPFParagraph p = d.createParagraph();
        p.setSpacingBefore(240);
        run(p, text, 13, true);
    }

    /** 한글(eastAsia)까지 글꼴을 적는다. 영문 칸만 적으면 한글은 뷰어 기본 글꼴(명조 계열)로 나온다. */
    private static void setFont(CTRPr pr) {
        CTFonts f = pr.sizeOfRFontsArray() > 0 ? pr.getRFontsArray(0) : pr.addNewRFonts();
        f.setAscii(FONT);
        f.setHAnsi(FONT);
        f.setEastAsia(FONT);
        f.setCs(FONT);
    }

    /** 문서 기본 글꼴도 같게 해서, 직접 글꼴을 적지 않은 글자(빈 단락 등)도 맞춘다. */
    private static void defaultFont(XWPFDocument d) {
        CTFonts f = CTFonts.Factory.newInstance();
        f.setAscii(FONT);
        f.setHAnsi(FONT);
        f.setEastAsia(FONT);
        f.setCs(FONT);
        d.createStyles().setDefaultFonts(f);
    }

    private static void run(XWPFParagraph p, String text, int size, boolean bold) {
        XWPFRun r = p.createRun();
        setFont(r.getCTR().isSetRPr() ? r.getCTR().getRPr() : r.getCTR().addNewRPr());
        r.setFontSize(size);
        r.setBold(bold);
        r.setText(text == null ? "" : text);
    }

    /**
     * 표를 쪽 본문 너비 전체로 펴고 열 너비를 비율로 나눈다.
     * 비율(%) 너비는 Word만 알아보고 Pages·미리보기·LibreOffice는 무시해서 표가 왼쪽에 몰리므로,
     * 표 너비·열 격자·칸 너비를 모두 고정 값(twip)으로 적고 레이아웃도 고정으로 한다.
     */
    private static void fullWidth(XWPFTable t, int... percents) {
        int total = 0;
        for (int p : percents) {
            total += p;
        }
        int[] widths = new int[percents.length];
        int used = 0;
        for (int i = 0; i < widths.length; i++) {
            widths[i] = i == widths.length - 1 ? CONTENT_WIDTH - used : CONTENT_WIDTH * percents[i] / total;
            used += widths[i];
        }
        CTTblPr pr = t.getCTTbl().getTblPr() == null ? t.getCTTbl().addNewTblPr() : t.getCTTbl().getTblPr();
        CTTblWidth tblW = pr.isSetTblW() ? pr.getTblW() : pr.addNewTblW();
        tblW.setType(STTblWidth.DXA);
        tblW.setW(BigInteger.valueOf(CONTENT_WIDTH));
        (pr.isSetTblLayout() ? pr.getTblLayout() : pr.addNewTblLayout()).setType(STTblLayoutType.FIXED);

        CTTblGrid grid = t.getCTTbl().getTblGrid() == null ? t.getCTTbl().addNewTblGrid() : t.getCTTbl().getTblGrid();
        while (grid.sizeOfGridColArray() > 0) {
            grid.removeGridCol(0);
        }
        for (int w : widths) {
            grid.addNewGridCol().setW(BigInteger.valueOf(w));
        }
        for (XWPFTableRow row : t.getRows()) {
            for (int i = 0; i < widths.length && i < row.getTableCells().size(); i++) {
                CTTcPr tcPr = row.getCell(i).getCTTc().isSetTcPr() ? row.getCell(i).getCTTc().getTcPr() : row.getCell(i).getCTTc().addNewTcPr();
                CTTblWidth tcW = tcPr.isSetTcW() ? tcPr.getTcW() : tcPr.addNewTcW();
                tcW.setType(STTblWidth.DXA);
                tcW.setW(BigInteger.valueOf(widths[i]));
            }
        }
    }

    /** A4 세로, 좌우 여백 2cm. 표 너비를 이 본문 너비에 맞춘다. */
    private static void a4Page(XWPFDocument d) {
        CTSectPr sect = d.getDocument().getBody().isSetSectPr() ? d.getDocument().getBody().getSectPr() : d.getDocument().getBody().addNewSectPr();
        CTPageSz size = sect.isSetPgSz() ? sect.getPgSz() : sect.addNewPgSz();
        size.setW(BigInteger.valueOf(PAGE_WIDTH));
        size.setH(BigInteger.valueOf(16838));
        CTPageMar mar = sect.isSetPgMar() ? sect.getPgMar() : sect.addNewPgMar();
        mar.setLeft(BigInteger.valueOf(MARGIN));
        mar.setRight(BigInteger.valueOf(MARGIN));
        mar.setTop(BigInteger.valueOf(1134));
        mar.setBottom(BigInteger.valueOf(1134));
    }

    private static void cell(XWPFTable t, int row, int col, String text, boolean bold) {
        XWPFParagraph p = t.getRow(row).getCell(col).getParagraphs().get(0);
        run(p, text, 9, bold);
    }
}
