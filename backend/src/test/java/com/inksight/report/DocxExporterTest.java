package com.inksight.report;

import com.inksight.exam.ExamDocument;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblWidth;

import java.io.ByteArrayInputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocxExporterTest {
    @Test
    void tablesSpanFullPageWidth() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("나비");
        doc.getResponses().add(r);

        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards"))).export(doc)))) {
            assertFalse(out.getTables().isEmpty());
            var pg = out.getDocument().getBody().getSectPr();
            int content = ((Number) pg.getPgSz().getW()).intValue() - ((Number) pg.getPgMar().getLeft()).intValue()
                    - ((Number) pg.getPgMar().getRight()).intValue();
            for (XWPFTable t : out.getTables()) {
                var w = t.getCTTbl().getTblPr().getTblW();
                // 비율(%) 너비는 Pages·미리보기가 무시하므로 고정 값이어야 한다
                assertEquals(STTblWidth.DXA, w.getType());
                assertEquals(content, ((Number) w.getW()).intValue(), "표가 본문 너비 전체를 차지해야 합니다");
                int grid = 0;
                for (var col : t.getCTTbl().getTblGrid().getGridColList()) {
                    grid += ((Number) col.getW()).intValue();
                }
                assertEquals(content, grid, "열 너비의 합이 본문 너비와 같아야 합니다");
                var b = t.getCTTbl().getTblPr().getTblBorders();
                assertTrue(b != null && b.isSetTop() && b.isSetBottom() && b.isSetLeft() && b.isSetRight()
                        && b.isSetInsideH() && b.isSetInsideV(), "표 테두리와 칸 선이 있어야 합니다");
                assertEquals(STTblLayoutType.FIXED, t.getCTTbl().getTblPr().getTblLayout().getType());
                assertTrue(((Number) t.getRow(0).getCell(0).getCTTc().getTcPr().getTcW().getW()).intValue() > 0);
            }
        }
    }

    @Test
    void koreanTextUsesMalgunGothic() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards"))).export(doc)))) {
            var f = out.getParagraphs().getFirst().getRuns().getFirst().getCTR().getRPr().getRFontsArray(0);
            assertEquals("맑은 고딕", f.getEastAsia(), "한글 글꼴이 지정되어야 합니다");
            assertEquals("맑은 고딕", f.getAscii());
            String styles = new String(out.getStyles().getPackagePart().getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(styles.contains("w:eastAsia=\"맑은 고딕\""), "문서 기본 글꼴도 맑은 고딕이어야 합니다");
        }
    }

    @Test
    void cardImagesWithMarksAreInsertedIntoTable() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response part = new ExamDocument.Response();
        part.setNo(1);
        part.setCard("I");
        part.setResponse("나비");
        ExamDocument.Mark m = new ExamDocument.Mark();
        m.setOrder(1);
        m.setCenterX(0.5);
        m.setCenterY(0.5);
        m.setRadiusX(0.2);
        m.setRadiusY(0.2);
        part.getMarks().add(m);
        ExamDocument.Response whole = new ExamDocument.Response();
        whole.setNo(2);
        whole.setCard("V");
        whole.setResponse("박쥐");
        whole.setWholeW(true);
        doc.getResponses().add(part);
        doc.getResponses().add(whole);

        CardImageRenderer renderer = new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards"));
        byte[] plain = renderer.render(new ExamDocument.Response() {{
            setNo(9);
            setCard("I");
        }});
        byte[] marked = renderer.render(part);
        assertTrue(marked != null && marked.length > 0);
        assertFalse(Arrays.equals(plain, marked), "표시 영역이 그림에 합쳐져야 합니다");

        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(new DocxExporter(renderer).export(doc)))) {
            assertEquals(3, out.getAllPictures().size(), "카드 그림 2장 + 맨 끝 로고 1장");
            var size = out.getTables().getFirst().getRow(1).getCell(2).getParagraphs().getFirst().getRuns().getFirst()
                    .getCTR().getDrawingArray(0).getInlineArray(0).getExtent();
            var image = javax.imageio.ImageIO.read(new ByteArrayInputStream(marked));
            assertEquals((double) image.getWidth() / image.getHeight(), (double) size.getCx() / size.getCy(), 0.001,
                    "그림이 찌그러지지 않아야 합니다");
        }
    }

    @Test
    void wholeResponseImageKeepsTheMarksDrawnWithIt() {
        // W 반응에서도 눈이나 입처럼 짚은 부분을 함께 그릴 수 있고 화면에는 둘 다 보인다
        CardImageRenderer renderer = new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards"));
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setWholeW(true);
        byte[] wholeOnly = renderer.render(r);

        ExamDocument.Mark m = new ExamDocument.Mark();
        m.setCenterX(0.5);
        m.setCenterY(0.5);
        m.setRadiusX(0.1);
        m.setRadiusY(0.1);
        r.getMarks().add(m);

        assertFalse(Arrays.equals(wholeOnly, renderer.render(r)), "W 그림에도 함께 그린 표시가 있어야 합니다");
    }

    @Test
    void findsCardImagesEvenWhenConfiguredPathIsWrong() {
        // 서버를 저장소 맨 위에서 띄우면 ../frontend/...가 틀어진다. 그래도 그림을 찾아야 한다
        CardImageRenderer renderer = new CardImageRenderer(java.nio.file.Path.of("../no-such-folder/cards"));
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        assertNotNull(renderer.render(r), "대체 경로에서 카드 그림을 찾아야 합니다");
    }

    @Test
    void tellsWhenCardImagesAreMissing() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-01-01");
        doc.setState(com.inksight.exam.ExamState.COMPLETE);
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("박쥐");
        doc.getResponses().add(r);
        CardImageRenderer none = new CardImageRenderer(java.nio.file.Path.of("/no-such-folder/cards")) {
            @Override public byte[] render(ExamDocument.Response x) { return null; }
        };
        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(new DocxExporter(none).export(doc)))) {
            assertTrue(out.getParagraphs().stream().anyMatch(p -> p.getText().contains("카드 그림 1개를 넣지 못했습니다")));
        }
    }

    @Test
    void fontFollowsDownloaderDevice() throws Exception {
        String mac = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15";
        String win = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36";
        assertEquals("Apple SD Gothic Neo", DocxExporter.fontFor(mac));
        assertEquals("Apple SD Gothic Neo", DocxExporter.fontFor("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)"));
        assertEquals("맑은 고딕", DocxExporter.fontFor(win));
        assertEquals("맑은 고딕", DocxExporter.fontFor(null));

        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        DocxExporter exporter = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")));
        for (String ua : new String[]{mac, win}) {
            String font = DocxExporter.fontFor(ua);
            try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc, font)))) {
                var f = out.getParagraphs().getFirst().getRuns().getFirst().getCTR().getRPr().getRFontsArray(0);
                assertEquals(font, f.getEastAsia());
                assertEquals(font, f.getAscii());
                String styles = new String(out.getStyles().getPackagePart().getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(styles.contains("w:eastAsia=\"" + font + "\""));
            }
        }
    }

    @Test
    void footerHasPageNumberFields() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards"))).export(doc)))) {
            var footers = out.getFooterList();
            assertEquals(1, footers.size());
            String xml = footers.getFirst().getParagraphs().getFirst().getCTP().xmlText();
            assertTrue(xml.contains("PAGE") && xml.contains("NUMPAGES"), "쪽 번호와 전체 쪽 수 필드가 있어야 합니다");
            assertTrue(xml.contains("center"));
            // 본문 구역에 바닥글이 연결되어 있어야 문서를 열 때 보인다
            assertTrue(out.getDocument().getBody().getSectPr().sizeOfFooterReferenceArray() > 0);
        }
    }

    @Test
    void codeColumnIsOmittedUntilThereAreCodes() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("나비");
        doc.getResponses().add(r);
        DocxExporter exporter = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")));

        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc)))) {
            var row = out.getTables().getFirst().getRow(0);
            assertEquals(5, row.getTableCells().size(), "부호가 없으면 열이 5개");
            assertTrue(row.getTableCells().stream().noneMatch(c -> c.getText().contains("부호")));
            // 열 너비의 합은 여전히 본문 너비 전체
            int sum = out.getTables().getFirst().getCTTbl().getTblGrid().getGridColList().stream().mapToInt(c -> ((Number) c.getW()).intValue()).sum();
            assertEquals(11906 - 2 * 1134, sum);
        }

        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setCode("F Wo W 1.2");
        c.setConfirmed(true);
        r.setCoding(c);
        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc)))) {
            var table = out.getTables().getFirst();
            assertEquals(6, table.getRow(0).getTableCells().size());
            assertEquals("부호", table.getRow(0).getCell(5).getText());
            assertEquals("F Wo W 1.2", table.getRow(1).getCell(5).getText());
        }
    }

    @Test
    void cardColumnShowsHowTheCardWasTurned() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        for (String rotation : new String[]{null, "<", ">", "v"}) {
            ExamDocument.Response r = new ExamDocument.Response();
            r.setCard("I");
            r.setRotation(rotation);
            doc.getResponses().add(r);
        }
        DocxExporter exporter = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")));

        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc)))) {
            var rows = out.getTables().getFirst().getRows();
            // 화면처럼 바로 본 카드는 표시 없이, 돌려 본 카드만 방향을 붙인다
            assertEquals(java.util.List.of("I", "I <", "I >", "I ∨"),
                    rows.stream().skip(1).map(row -> row.getCell(1).getText()).toList());
        }
    }

    @Test
    void lineBreaksSurviveAndControlCharactersAreDropped() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard("I");
        // 줄바꿈 세 가지(\r\n, \n, 워드에서 붙여 넣은 세로 탭)와 화면에 안 보이는 제어 문자
        r.setResponse("첫 줄\r\n둘째\n셋째\u000B넷째\u0001끝");
        doc.getResponses().add(r);
        DocxExporter exporter = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")));

        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc)))) {
            var cell = out.getTables().getFirst().getRow(1).getCell(3);
            var run = cell.getParagraphs().getFirst().getRuns().getFirst().getCTR();
            assertEquals(3, run.sizeOfBrArray(), "줄마다 Word의 줄바꿈이 있어야 합니다");
            assertEquals(java.util.List.of("첫 줄", "둘째", "셋째", "넷째끝"),
                    run.getTList().stream().map(t -> t.getStringValue()).toList());
        }
    }

    @Test
    void repeatsHeaderRowOnEveryPage() throws Exception {
        var doc = new ExamDocument();
        var response = new ExamDocument.Response();
        response.setCard("I");
        response.setResponse("나비");
        doc.getResponses().add(response);
        var summary = new com.inksight.score.ExamSummaryDto();
        summary.setFq(java.util.Map.of("FQx", java.util.Map.of("+", 1)));
        doc.setSummary(summary);

        byte[] file = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")))
                .export(doc);

        try (var d = new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(file))) {
            var headed = d.getTables().stream()
                    .filter(t -> "F2F2F2".equals(t.getRow(0).getCell(0).getColor()))
                    .toList();
            assertEquals(2, headed.size(), "반응 표와 형태질 표");
            headed.forEach(t -> assertTrue(t.getRow(0).isRepeatHeader(), "머리줄이 다음 쪽에도 나와야 합니다"));
        }
    }

    @Test
    void bodyShowsEveryValueUnderItsOwnHeading() throws Exception {
        var doc = new ExamDocument();
        doc.setClientCode("C-7");
        doc.setClientName("홍길동");
        doc.setExamDate("2026-12-13");
        doc.setState(com.inksight.exam.ExamState.REPORT);

        var coding = new ExamDocument.Coding();
        coding.setCode("Wo 1 Fo A P 1.0");
        var first = new ExamDocument.Response();
        first.setNo(1);
        first.setCard("I");
        first.setResponse("나비");
        first.setInquiry("날개 모양이요");
        first.setCoding(coding);
        var second = new ExamDocument.Response();
        second.setNo(2);
        second.setCard("II");
        second.setResponse("곰 두 마리");
        second.setInquiry("마주 보고 있어요");
        doc.getResponses().add(first);
        doc.getResponses().add(second);

        var summary = new com.inksight.score.ExamSummaryDto();
        summary.setLocation(ordered("Zf", 3, "DQ", ordered("+", 1)));
        summary.setFq(ordered("FQx", ordered("+", 1, "o", 2), "MQual", ordered("+", 0, "o", 4)));
        summary.setDeterminants(ordered("blends", java.util.List.of(), "single", ordered("M", 5), "pair", 6));
        // 저장된 순서와 달리 화면 순서(R, L, EB)로 나와야 한다
        summary.setCore(ordered("EB", ordered("left", 7, "right", 4.0), "R", 14, "L", null));
        summary.setSpecialIndices(ordered("PTI", ordered("score", 4, "positive", true),
                "OBS", ordered("positive", false)));
        summary.setNote("추가로 볼 것");
        doc.setSummary(summary);

        var report = new ExamDocument.Report();
        report.setText("첫 단락입니다.\n\n둘째 단락입니다.");
        doc.setReport(report);

        assertEquals(java.util.List.of(
                "로르샤흐 검사 결과지",
                "내담자 코드: C-7    내담자: 홍길동    검사일: 2026-12-13    진행 단계: 보고서 작성",
                "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.",
                "1. 반응과 부호",
                "번호 | 카드 | 표시 위치 | 반응 | 질문 단계 | 부호",
                "1 | I |  | 나비 | 날개 모양이요 | Wo 1 Fo A P 1.0 (확정 전)",
                "2 | II |  | 곰 두 마리 | 마주 보고 있어요 | ",
                "2. 구조적 요약 (주요 값)",
                "반응영역",
                "Zf | 3 | DQ + | 1 |  | ",
                "형태질",
                " | FQx | MQual",
                "+ | 1 | 0",
                "o | 2 | 4",
                "결정인",
                "혼합 | 없음 | M | 5 | (2) | 6",
                "핵심 (Core)",
                "R | 14 | L | - | EB | 7:4",
                "특수지표",
                "PTI | 4 (해당) | OBS | 해당 없음 |  | ",
                "※ 추가로 볼 것",
                "3. 해석",
                "첫 단락입니다.",
                "둘째 단락입니다.",
                "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다."),
                body(doc));
    }

    @Test
    void emptyExamSaysWhatIsNotWrittenYet() throws Exception {
        var doc = new ExamDocument();
        doc.setClientCode("C-7");
        doc.setExamDate("2026-12-13");
        doc.setState(com.inksight.exam.ExamState.COMPLETE); // 완료된 검사에는 "작성 중" 안내가 없다

        assertEquals(java.util.List.of(
                "로르샤흐 검사 결과지",
                "내담자 코드: C-7    검사일: 2026-12-13    진행 단계: 작성 완료",
                "1. 반응과 부호",
                "아직 작성되지 않음",
                "2. 구조적 요약 (주요 값)",
                "아직 작성되지 않음",
                "3. 해석",
                "아직 작성되지 않음",
                "※ 이 결과지의 해석은 가설이며, 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다."),
                body(doc));
    }

    /** 문서의 글을 위에서부터 읽는다. 표는 한 줄이 한 항목이다. 맨 끝 로고와 작성 안내는 뺀다. */
    private static java.util.List<String> body(ExamDocument doc) throws Exception {
        byte[] file = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")))
                .export(doc);
        var lines = new java.util.ArrayList<String>();
        try (var d = new XWPFDocument(new ByteArrayInputStream(file))) {
            for (var element : d.getBodyElements()) {
                if (element instanceof XWPFTable table) {
                    table.getRows().forEach(row -> lines.add(row.getTableCells().stream()
                            .map(c -> c.getText()).collect(java.util.stream.Collectors.joining(" | "))));
                } else if (element instanceof org.apache.poi.xwpf.usermodel.XWPFParagraph p && !p.getText().isBlank()) {
                    lines.add(p.getText());
                }
            }
        }
        return lines.subList(0, lines.size() - 2);
    }

    private static java.util.Map<String, Object> ordered(Object... pairs) {
        var map = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    void endsWithLogoAndInksightNote() throws Exception {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        DocxExporter exporter = new DocxExporter(new CardImageRenderer(java.nio.file.Path.of("../frontend/public/cards")));
        try (XWPFDocument out = new XWPFDocument(new ByteArrayInputStream(exporter.export(doc)))) {
            var ps = out.getParagraphs();
            assertEquals("이 보고서는 InkSight에서 작성되었습니다.", ps.getLast().getText());
            assertEquals("InkSight", ps.get(ps.size() - 2).getText());
            assertEquals(1, ps.get(ps.size() - 3).getRuns().getFirst().getEmbeddedPictures().size(), "맨 끝에 로고 그림이 있어야 합니다");
            assertEquals(org.apache.poi.xwpf.usermodel.ParagraphAlignment.CENTER, ps.getLast().getAlignment());
        }
    }
}
