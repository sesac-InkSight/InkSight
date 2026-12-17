package com.inksight.report;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamState;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.Borders;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDocDefaults;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTFonts;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSimpleField;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSpacing;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyles;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblWidth;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STJc;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STLineSpacingRule;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 검사를 Word(.docx)로 만든다. 어느 단계에서든 내려받을 수 있고, 아직 없는 부분은 "아직 작성되지 않음"으로 적는다.
 */
@Component
public class DocxExporter {
    /**
     * Windows(기본값)와 그 밖의 기기
     */
    public static final String FONT_WINDOWS = "맑은 고딕";
    /**
     * Mac·iPhone·iPad의 기본 한국어 고딕
     */
    public static final String FONT_MAC = "Apple SD Gothic Neo";
    private static final double IMAGE_CM = 3.6; // 표 안에 넣는 카드 그림의 가로
    private static final double LOGO_CM = 1.2; // 맨 끝 로고의 한 변
    private static final int LINE_SPACING = 360; // 줄 간격 1.5배
    private static final int PAGE_WIDTH = 11906; // A4 너비(twip, 1/20pt)
    private static final int MARGIN = 1134; // 2cm
    private static final int CONTENT_WIDTH = PAGE_WIDTH - 2 * MARGIN;
    private static final String NOT_YET = "아직 작성되지 않음";
    private final CardImageRenderer cards;

    public DocxExporter(CardImageRenderer cards) {
        this.cards = cards;
    }

    /**
     * 내려받는 사람의 기기(User-Agent)에 맞는 기본 고딕 글꼴을 고른다.
     */
    public static String fontFor(String userAgent) {
        String ua = userAgent == null ? "" : userAgent;
        boolean apple = ua.contains("Macintosh") || ua.contains("Mac OS X") || ua.contains("iPhone") || ua.contains("iPad");
        return apple ? FONT_MAC : FONT_WINDOWS;
    }

    /**
     * 확정된 부호, 없으면 AI 제안(확정 전), 둘 다 없으면 빈칸
     */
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

    private static void heading(String font, XWPFDocument d, String text) {
        XWPFParagraph p = d.createParagraph();
        p.setSpacingBefore(240);
        run(font, p, text, 13, true);
    }

    /**
     * 한글(eastAsia)까지 글꼴을 적는다. 영문 칸만 적으면 한글은 뷰어 기본 글꼴(명조 계열)로 나온다.
     */
    private static void setFont(String font, CTRPr pr) {
        CTFonts f = pr.sizeOfRFontsArray() > 0 ? pr.getRFontsArray(0) : pr.addNewRFonts();
        f.setAscii(font);
        f.setHAnsi(font);
        f.setEastAsia(font);
        f.setCs(font);
    }

    /**
     * 문서 스타일: 기본 글꼴과 줄 간격(1.5배), 기본 단락(Normal), 제목(Title, 가운데 정렬).
     * 뷰어마다 직접 적은 서식을 무시하기도 해서, 스타일과 직접 서식을 둘 다 적는다.
     */
    private static void defineStyles(String font, XWPFDocument d) {
        CTStyles styles = CTStyles.Factory.newInstance();
        CTDocDefaults defaults = styles.addNewDocDefaults();
        CTRPr rpr = defaults.addNewRPrDefault().addNewRPr();
        setFont(font, rpr);
        var ppr = defaults.addNewPPrDefault().addNewPPr();
        lineSpacing(ppr.addNewSpacing());

        CTStyle normal = styles.addNewStyle();
        normal.setType(STStyleType.PARAGRAPH);
        try (org.apache.xmlbeans.XmlCursor c = normal.newCursor()) {
            c.setAttributeText(new javax.xml.namespace.QName("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "default", "w"), "1");
        }
        normal.setStyleId("Normal");
        normal.addNewName().setVal("Normal");
        lineSpacing(normal.addNewPPr().addNewSpacing());

        CTStyle title = styles.addNewStyle();
        title.setType(STStyleType.PARAGRAPH);
        title.setStyleId("Title");
        title.addNewName().setVal("Title");
        title.addNewBasedOn().setVal("Normal");
        title.addNewPPr().addNewJc().setVal(STJc.CENTER);
        d.createStyles().setStyles(styles);
    }

    /**
     * 문서 맨 끝: 가는 선 아래에 로고, "InkSight" 글자, 작성 안내를 가운데 정렬로 적는다.
     */
    private static void signature(String font, XWPFDocument d) {
        XWPFParagraph logo = d.createParagraph();
        logo.setAlignment(ParagraphAlignment.CENTER);
        logo.setBorderTop(Borders.SINGLE);
        logo.setSpacingBefore(480);
        logo.setKeepNext(true); // 로고와 문구가 쪽을 가르며 떨어지지 않게
        try (InputStream in = DocxExporter.class.getResourceAsStream("/report/inksight-logo.png")) {
            if (in != null) {
                double size = LOGO_CM / 2.54 * 72;
                logo.createRun().addPicture(in, XWPFDocument.PICTURE_TYPE_PNG, "inksight-logo.png",
                        Units.toEMU(size), Units.toEMU(size));
            }
        } catch (InvalidFormatException | IOException e) {
            // 로고를 못 넣어도 문서는 만든다
        }
        // 로고를 넣은 줄은 배수 간격을 쓰면 위아래가 벌어지므로 1배로 둔다
        CTSpacing sp = logo.getCTP().getPPr().isSetSpacing() ? logo.getCTP().getPPr().getSpacing() : logo.getCTP().getPPr().addNewSpacing();
        sp.setLine(BigInteger.valueOf(240));
        sp.setLineRule(STLineSpacingRule.AUTO);

        XWPFParagraph name = d.createParagraph();
        name.setAlignment(ParagraphAlignment.CENTER);
        name.setKeepNext(true);
        run(font, name, "Ink", 13, false);
        run(font, name, "Sight", 13, true);
        // 화면 로고처럼 "Sight"만 강조색(보라)
        name.getRuns().get(1).setColor("4F46E5");

        XWPFParagraph note = d.createParagraph();
        note.setAlignment(ParagraphAlignment.CENTER);
        run(font, note, "이 보고서는 InkSight에서 작성되었습니다.", 9, false);
        note.getRuns().getFirst().setColor("667085");
    }

    /**
     * 모든 쪽 아래 가운데에 "현재 쪽 / 전체 쪽" 번호를 넣는다. 쪽 수는 문서를 여는 앱이 계산한다(PAGE·NUMPAGES 필드).
     */
    private static void pageNumber(String font, XWPFDocument d) {
        XWPFFooter footer = d.createFooter(HeaderFooterType.DEFAULT);
        XWPFParagraph p = footer.createParagraph();
        p.setAlignment(ParagraphAlignment.CENTER);
        field(font, p, "PAGE");
        run(font, p, " / ", 9, false);
        field(font, p, "NUMPAGES");
    }

    private static void field(String font, XWPFParagraph p, String instruction) {
        CTSimpleField f = p.getCTP().addNewFldSimple();
        f.setInstr(" " + instruction + " ");
        CTR r = f.addNewR();
        CTRPr rpr = r.addNewRPr();
        setFont(font, rpr);
        rpr.addNewSz().setVal(BigInteger.valueOf(18)); // 9pt
        r.addNewT().setStringValue("1"); // 앱이 열 때 실제 번호로 바꾼다
    }

    /**
     * 줄 간격: 글자 높이의 1.5배(240 = 1배)
     */
    private static void lineSpacing(CTSpacing sp) {
        sp.setLine(BigInteger.valueOf(LINE_SPACING));
        sp.setLineRule(STLineSpacingRule.AUTO);
    }

    private static void run(String font, XWPFParagraph p, String text, int size, boolean bold) {
        if (!p.getCTP().isSetPPr() || !p.getCTP().getPPr().isSetSpacing() || !p.getCTP().getPPr().getSpacing().isSetLine()) {
            lineSpacing(p.getCTP().isSetPPr() && p.getCTP().getPPr().isSetSpacing() ? p.getCTP().getPPr().getSpacing()
                    : (p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr()).addNewSpacing());
        }
        XWPFRun r = p.createRun();
        setFont(font, r.getCTR().isSetRPr() ? r.getCTR().getRPr() : r.getCTR().addNewRPr());
        r.setFontSize(size);
        r.setBold(bold);
        r.setText(text == null ? "" : text);
    }

    /**
     * 표 바깥과 안쪽 칸마다 가는 검은 선을 두르고, 글자가 선에 붙지 않게 칸 안쪽 여백을 준다.
     */
    private static void borders(XWPFTable t) {
        t.setTopBorder(XWPFTable.XWPFBorderType.SINGLE, 6, 0, "000000");
        t.setBottomBorder(XWPFTable.XWPFBorderType.SINGLE, 6, 0, "000000");
        t.setLeftBorder(XWPFTable.XWPFBorderType.SINGLE, 6, 0, "000000");
        t.setRightBorder(XWPFTable.XWPFBorderType.SINGLE, 6, 0, "000000");
        t.setInsideHBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "7F7F7F");
        t.setInsideVBorder(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "7F7F7F");
        t.setCellMargins(60, 100, 60, 100); // 위, 왼쪽, 아래, 오른쪽(twip)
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

    /**
     * A4 세로, 좌우 여백 2cm. 표 너비를 이 본문 너비에 맞춘다.
     */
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

    private static void cell(String font, XWPFTable t, int row, int col, String text, boolean bold) {
        XWPFParagraph p = t.getRow(row).getCell(col).getParagraphs().getFirst();
        run(font, p, text, 9, bold);
    }

    public byte[] export(ExamDocument doc) {
        return export(doc, FONT_WINDOWS);
    }

    public byte[] export(ExamDocument doc, String font) {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            a4Page(d);
            defineStyles(font, d);
            pageNumber(font, d);
            XWPFParagraph title = d.createParagraph();
            title.setStyle("Title");
            title.setAlignment(ParagraphAlignment.CENTER); // 스타일을 무시하는 뷰어를 위해 직접 서식도 적는다
            run(font, title, "로르샤흐 검사 결과지", 18, true);

            XWPFParagraph info = d.createParagraph();
            run(font, info, "내담자 코드: " + doc.getClientCode()
                    + (doc.getClientName() == null ? "" : "    내담자: " + doc.getClientName())
                    + "    검사일: " + doc.getExamDate()
                    + "    진행 단계: " + doc.getState().getLabel(), 10, false);
            if (doc.getState() != ExamState.COMPLETE) {
                run(font, d.createParagraph(), "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.", 9, false);
            }

            heading(font, d, "1. 반응과 부호");
            if (doc.getResponses().isEmpty()) {
                run(font, d.createParagraph(), NOT_YET, 10, false);
            } else {
                // 부호가 하나도 없으면(AI 분석 전) 부호 열 자체를 만들지 않는다
                boolean hasCode = doc.getResponses().stream().anyMatch(x -> !codeText(x.getCoding()).isEmpty());
                XWPFTable codes = d.createTable(doc.getResponses().size() + 1, hasCode ? 6 : 5);
                if (hasCode) {
                    fullWidth(codes, 6, 6, 24, 18, 27, 19);
                } else {
                    fullWidth(codes, 7, 7, 26, 22, 38);
                }
                borders(codes);
                for (XWPFTableCell head : codes.getRow(0).getTableCells()) {
                    head.setColor("F2F2F2"); // 머리줄은 옅은 회색
                }
                cell(font, codes, 0, 0, "번호", true);
                cell(font, codes, 0, 1, "카드", true);
                cell(font, codes, 0, 2, "표시 위치", true);
                cell(font, codes, 0, 3, "반응", true);
                cell(font, codes, 0, 4, "질문 단계", true);
                if (hasCode) {
                    cell(font, codes, 0, 5, "부호", true);
                }
                int missing = 0;
                for (int i = 0; i < doc.getResponses().size(); i++) {
                    ExamDocument.Response r = doc.getResponses().get(i);
                    cell(font, codes, i + 1, 0, String.valueOf(r.getNo()), false);
                    cell(font, codes, i + 1, 1, r.getCard(), false);
                    if (!picture(codes, i + 1, r)) {
                        missing++;
                    }
                    cell(font, codes, i + 1, 3, r.getResponse(), false);
                    cell(font, codes, i + 1, 4, r.getInquiry(), false);
                    if (hasCode) {
                        cell(font, codes, i + 1, 5, codeText(r.getCoding()), false);
                    }
                }
                if (missing > 0) {
                    run(font, d.createParagraph(), "※ 카드 그림 " + missing + "개를 넣지 못했습니다. 서버의 카드 그림 폴더"
                            + "(inksight.card-image-path)를 확인해 주세요.", 9, false);
                }
            }

            heading(font, d, "2. 구조적 요약 (주요 값)");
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
                borders(t);
                for (int i = 0; i < rows.size(); i++) {
                    cell(font, t, i / perRow, (i % perRow) * 2, rows.get(i).getKey(), true);
                    cell(font, t, i / perRow, (i % perRow) * 2 + 1, String.valueOf(rows.get(i).getValue()), false);
                }
            } else {
                run(font, d.createParagraph(), NOT_YET, 10, false);
            }

            heading(font, d, "3. 해석");
            String text = doc.getReport() == null ? null : doc.getReport().getText();
            if (text == null || text.isBlank()) {
                run(font, d.createParagraph(), NOT_YET, 10, false);
            } else {
                for (String para : text.split("\\n+")) {
                    run(font, d.createParagraph(), para, 11, false);
                }
            }
            XWPFParagraph note = d.createParagraph();
            run(font, note, "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다.", 9, false);

            signature(font, d);

            d.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 카드 그림에 표시 영역을 합친 그림을 칸에 넣는다. 그림 파일이 없으면 빈칸으로 두고 false를 돌려준다.
     */
    private boolean picture(XWPFTable t, int row, ExamDocument.Response r) {
        byte[] png = cards.render(r);
        double aspect = cards.aspect(r);
        if (png == null || aspect <= 0) {
            return false;
        }
        double w = IMAGE_CM / 2.54 * 72; // pt
        try {
            XWPFParagraph holder = t.getRow(row).getCell(2).getParagraphs().getFirst();
            // 그림이 든 줄은 배수 간격을 쓰면 위아래가 벌어지므로 1배로 둔다
            CTPPr hp = holder.getCTP().isSetPPr() ? holder.getCTP().getPPr() : holder.getCTP().addNewPPr();
            CTSpacing sp = hp.isSetSpacing() ? hp.getSpacing() : hp.addNewSpacing();
            sp.setLine(BigInteger.valueOf(240));
            sp.setLineRule(STLineSpacingRule.AUTO);
            holder.createRun().addPicture(new ByteArrayInputStream(png),
                    XWPFDocument.PICTURE_TYPE_PNG, "card-" + r.getCard() + "-" + r.getNo() + ".png",
                    Units.toEMU(w), Units.toEMU(w / aspect));
            return true;
        } catch (InvalidFormatException | IOException e) {
            throw new IllegalStateException("카드 그림을 문서에 넣지 못했습니다.", e);
        }
    }
}
