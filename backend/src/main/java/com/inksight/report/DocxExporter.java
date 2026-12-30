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
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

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
    static final String DRAFT_NOTE = "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.";
    static final String LOGO = "/report/inksight-logo.png";
    private static final String NOT_YET = "아직 작성되지 않음";
    static final Map<String, String> SUMMARY_LABELS = Map.ofEntries(
        Map.entry("location", "반응영역"), Map.entry("fq", "형태질"), Map.entry("determinants", "결정인"),
        Map.entry("contents", "반응내용"), Map.entry("approach", "접근방식"), Map.entry("specialScores", "특수점수"),
        Map.entry("core", "핵심 (Core)"), Map.entry("ideation", "관념 (Ideation)"), Map.entry("affect", "정서 (Affect)"),
        Map.entry("mediation", "중재 (Mediation)"), Map.entry("processing", "처리 (Processing)"), Map.entry("interpersonal", "대인관계 (Interpersonal)"),
        Map.entry("selfPerception", "자기지각 (Self-perception)"), Map.entry("specialIndices", "특수지표")
    );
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
    static String codeText(ExamDocument.Coding c) {
        if (c == null) {
            return "";
        }
        if (c.isConfirmed() && c.getCode() != null) {
            return c.getCode();
        }
        String draft = c.getCode() != null ? c.getCode() : c.getAiCode();
        return draft == null || draft.isBlank() ? "" : draft + " (확정 전)";
    }

    /** 카드 칸의 글자. 돌려 본 카드는 기록 화면과 같은 기호(&lt; &gt; ∨)를 붙인다 */
    static String cardText(ExamDocument.Response r) {
        if (r.getRotation() == null) {
            return r.getCard();
        }
        return r.getCard() + " " + ("v".equals(r.getRotation()) ? "∨" : r.getRotation());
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
        try (InputStream in = DocxExporter.class.getResourceAsStream(LOGO)) {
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
        CTPPr ppr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
        CTSpacing sp = ppr.isSetSpacing() ? ppr.getSpacing() : ppr.addNewSpacing();
        if (!sp.isSetLine()) {
            lineSpacing(sp);
        }
        XWPFRun r = p.createRun();
        setFont(font, r.getCTR().isSetRPr() ? r.getCTR().getRPr() : r.getCTR().addNewRPr());
        r.setFontSize(size);
        r.setBold(bold);
        // w:t 안의 줄바꿈 글자는 Word에서 공백으로 보이므로 줄마다 나눠 줄바꿈을 넣는다. 그 밖의 제어 문자는 지운다
        String[] lines = (text == null ? "" : text).split("\\r\\n|[\\r\\n\\u000B\\u2028]", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                r.addBreak();
            }
            r.setText(lines[i].replaceAll("[\\p{Cc}&&[^\t]]", ""), i); // i번째 글 칸(없으면 줄바꿈 뒤에 새로 생긴다)
        }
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

    /**
     * 구조적 요약 섹션 소제목. 소제목만 쪽 끝에 남고 표가 다음 쪽으로 넘어가지 않게 다음 단락과 붙여 둔다.
     */
    private static void summaryLabel(String font, XWPFDocument d, String text) {
        XWPFParagraph p = d.createParagraph();
        p.setSpacingBefore(160);
        p.setKeepNext(true);
        run(font, p, text, 10, true);
    }

    /**
     * 구조적 요약 값 하나를 결과지에 적을 글자로 바꾼다.
     * {left, right} → "7:4", 특수지표 → "6" / "4 (해당)" / "해당 없음", 목록 → "W, D", 1.0 → "1"
     */
    static String summaryText(Object v) {
        if (v == null) {
            return "-";
        }
        if (v instanceof List<?> list) {
            return list.isEmpty() ? "-" : list.stream().map(String::valueOf).collect(Collectors.joining(", "));
        }
        if (v instanceof Map<?, ?> m) {
            if (m.containsKey("left") && m.containsKey("right")) {
                return summaryText(m.get("left")) + ":" + summaryText(m.get("right"));
            }
            if (m.containsKey("positive")) {
                boolean positive = Boolean.TRUE.equals(m.get("positive"));
                Object score = m.get("score");
                if (score != null) {
                    return score + (positive ? " (해당)" : "");
                }
                return positive ? "해당" : "해당 없음";
            }
            return m.entrySet().stream()
                .map(x -> x.getKey() + " " + summaryText(x.getValue()))
                .collect(Collectors.joining(", "));
        }
        if (v instanceof Double || v instanceof Float) {
            return new BigDecimal(v.toString()).stripTrailingZeros().toPlainString();
        }
        return String.valueOf(v);
    }

    /**
     * 섹션을 (항목, 값) 목록으로 편다. location 의 DQ 처럼 안에 항목이 더 있으면 "DQ +" 식으로 풀어 적는다.
     */
    static List<String[]> summaryRows(Map<?, ?> section) {
        List<String[]> rows = new ArrayList<>();
        section.forEach((k, v) -> {
            if (v instanceof Map<?, ?> sub && !sub.containsKey("left") && !sub.containsKey("positive")) {
                sub.forEach((sk, sv) -> rows.add(new String[]{k + " " + sk, summaryText(sv)}));
            } else {
                rows.add(new String[]{String.valueOf(k), summaryText(v)});
            }
        });
        return rows;
    }

    /**
     * 결정인: 혼합 → 단일 결정인들 → (2) 순서로 적는다.
     */
    static List<String[]> determinantRows(Map<?, ?> det) {
        List<String[]> rows = new ArrayList<>();
        Object blends = det.get("blends");
        rows.add(new String[]{"혼합", blends instanceof List<?> l && l.isEmpty() ? "없음" : summaryText(blends)});
        if (det.get("single") instanceof Map<?, ?> single) {
            single.forEach((k, v) -> rows.add(new String[]{String.valueOf(k), summaryText(v)}));
        }
        rows.add(new String[]{"(2)", summaryText(det.get("pair"))});
        return rows;
    }

    /**
     * (항목, 값)을 한 줄에 3쌍씩 표로 적는다. 항목 칸은 굵게.
     */
    private static void pairTable(String font, XWPFDocument d, List<String[]> rows) {
        int perRow = 3;
        int lines = (rows.size() + perRow - 1) / perRow;
        if (lines == 0) {
            return;
        }
        XWPFTable t = d.createTable(lines, perRow * 2);
        fullWidth(t, 18, 15, 18, 15, 18, 16);
        borders(t);
        for (int i = 0; i < rows.size(); i++) {
            cell(font, t, i / perRow, (i % perRow) * 2, rows.get(i)[0], true);
            cell(font, t, i / perRow, (i % perRow) * 2 + 1, rows.get(i)[1], false);
        }
        compact(t);
    }

    /** 결과지 첫머리의 내담자 정보 한 줄. 한글(.hwpx) 결과지도 같이 쓴다 */
    static String infoText(ExamDocument doc) {
        return "내담자 코드: " + doc.getClientCode()
                + (doc.getClientName() == null ? "" : "    내담자: " + doc.getClientName())
                + "    검사일: " + doc.getExamDate()
                + "    진행 단계: " + doc.getState().getLabel();
    }

    /**
     * 형태질 표의 글자. 행 = 수준(+, o, u, -, none), 열 = 그룹(FQx, MQual, W+D)이고 첫 줄은 ["", 그룹...]이다.
     * 그룹 안에 수준이 없는 모양이면 빈 목록. 한글(.hwpx) 결과지도 같이 쓴다
     */
    static List<List<String>> fqGrid(Map<?, ?> fq) {
        List<Object> groups = new ArrayList<>(fq.keySet());
        if (groups.isEmpty() || !(fq.get(groups.getFirst()) instanceof Map<?, ?> first)) {
            return List.of();
        }
        List<List<String>> grid = new ArrayList<>();
        List<String> head = new ArrayList<>(List.of(""));
        groups.forEach(g -> head.add(String.valueOf(g)));
        grid.add(head);
        for (Object level : first.keySet()) {
            List<String> row = new ArrayList<>(List.of(String.valueOf(level)));
            for (Object g : groups) {
                row.add(summaryText(fq.get(g) instanceof Map<?, ?> gm ? gm.get(level) : null));
            }
            grid.add(row);
        }
        return grid;
    }

    /** 형태질 표를 그린다. 머리줄은 옅은 회색. */
    private static void fqTable(String font, XWPFDocument d, Map<?, ?> fq) {
        List<List<String>> grid = fqGrid(fq);
        if (grid.isEmpty()) {
            return;
        }
        int columns = grid.getFirst().size();
        XWPFTable t = d.createTable(grid.size(), columns);
        int[] percents = new int[columns];
        percents[0] = 25;
        for (int i = 1; i < columns; i++) {
            percents[i] = 75 / (columns - 1);
        }
        fullWidth(t, percents);
        borders(t);
        t.getRow(0).setRepeatHeader(true);
        for (XWPFTableCell head : t.getRow(0).getTableCells()) {
            head.setColor("F2F2F2");
        }
        for (int r = 0; r < grid.size(); r++) {
            for (int c = 0; c < columns; c++) {
                cell(font, t, r, c, grid.get(r).get(c), r == 0 || c == 0);
            }
        }
        compact(t);
    }

    /**
     * 구조적 요약 표를 촘촘하게: 칸 안 줄 간격 1배, 단락 앞뒤 간격 0, 칸 위아래 여백을 줄인다.
     * borders() 가 칸 여백을 설정하므로 borders() 와 칸 내용 채우기가 끝난 뒤에 부른다.
     */
    private static void compact(XWPFTable t) {
        t.setCellMargins(20, 80, 20, 80); // 위, 왼쪽, 아래, 오른쪽(twip)
        for (XWPFTableRow row : t.getRows()) {
            for (XWPFTableCell c : row.getTableCells()) {
                for (XWPFParagraph p : c.getParagraphs()) {
                    CTPPr ppr = p.getCTP().isSetPPr() ? p.getCTP().getPPr() : p.getCTP().addNewPPr();
                    CTSpacing sp = ppr.isSetSpacing() ? ppr.getSpacing() : ppr.addNewSpacing();
                    sp.setLine(BigInteger.valueOf(240));
                    sp.setLineRule(STLineSpacingRule.AUTO);
                    sp.setBefore(BigInteger.ZERO);
                    sp.setAfter(BigInteger.ZERO);
                }
            }
        }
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
            run(font, info, infoText(doc), 10, false);
            if (doc.getState() != ExamState.COMPLETE) {
                run(font, d.createParagraph(), DRAFT_NOTE, 9, false);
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
                codes.getRow(0).setRepeatHeader(true);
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
                    cell(font, codes, i + 1, 1, cardText(r), false);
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
            if (doc.getSummary() == null) {
                run(font, d.createParagraph(), NOT_YET, 10, false);
            } else {
                Map<String, Object> summary = ReportService.effectiveSummary(doc);
                for (Map.Entry<String, Object> e : summary.entrySet()) {
                    if (!(e.getValue() instanceof Map<?, ?> section) || section.isEmpty()) {
                        continue;
                    }
                    // 섹션 소제목 (반응영역, 형태질, ...)
                    summaryLabel(font, d, SUMMARY_LABELS.getOrDefault(e.getKey(), e.getKey()));

                    if ("fq".equals(e.getKey())) {
                        fqTable(font, d, section);                      // 형태질: 수준 × 그룹 표
                    } else if ("determinants".equals(e.getKey())) {
                        pairTable(font, d, determinantRows(section));   // 결정인: 혼합 / 단일 / (2)
                    } else {
                        pairTable(font, d, summaryRows(section));
                    }
                }
                String note = doc.getSummary().getNote();
                if (note != null && !note.isBlank()) {
                    run(font, d.createParagraph(), "※ " + note, 9, false);
                }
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
        if (png == null) {
            return false;
        }
        ByteBuffer pixels = ByteBuffer.wrap(png, 16, 8); // PNG 머리(IHDR)의 가로·세로
        double aspect = (double) pixels.getInt() / pixels.getInt();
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
