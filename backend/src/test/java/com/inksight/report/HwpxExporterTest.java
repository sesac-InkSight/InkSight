package com.inksight.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.inksight.exam.ExamDocument;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HwpxExporterTest {
    @Test
    void payloadFollowsDocxRules() {
        ExamDocument doc = new ExamDocument();
        doc.setClientCode("C-1");
        doc.setExamDate("2026-12-13");
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("나비");
        doc.getResponses().add(r);

        Map<String, Object> p = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")), (org.springframework.web.client.RestClient) null).payload(doc);

        assertTrue(((String) p.get("info")).contains("C-1"));
        assertFalse((Boolean) p.get("has_codes"), "부호가 없으면 부호 열을 만들지 않는다");
        assertEquals("", ((List<Map<String, Object>>) p.get("responses")).getFirst().get("inquiry"));
        assertEquals("", p.get("report"));
        assertTrue(((List<?>) p.get("sections")).isEmpty());
        assertTrue(p.containsKey("draft_note"), "완료 전이면 작성 중 안내가 있다");
        assertTrue(String.valueOf(p.get("logo_b64")).startsWith("iVBOR"), "맨 끝에 넣을 로고(PNG)를 함께 보낸다");
    }

    @Test
    void payloadCarriesEveryValueInItsOwnField() {
        var doc = new ExamDocument();
        doc.setClientCode("C-7");
        doc.setClientName("홍길동");
        doc.setExamDate("2026-12-13");
        doc.setState(com.inksight.exam.ExamState.REPORT);

        var coding = new ExamDocument.Coding();
        coding.setCode("Wo 1 Fo A P 1.0");
        var response = new ExamDocument.Response();
        response.setNo(1);
        response.setCard("I");
        response.setResponse("나비");
        response.setInquiry("날개 모양이요");
        response.setCoding(coding);
        doc.getResponses().add(response);

        var summary = new com.inksight.score.ExamSummaryDto();
        summary.setLocation(ordered("Zf", 3, "DQ", ordered("+", 1)));
        summary.setFq(ordered("FQx", ordered("+", 1, "o", 2), "MQual", ordered("+", 0, "o", 4)));
        summary.setDeterminants(ordered("blends", List.of(), "single", ordered("M", 5), "pair", 6));
        summary.setCore(ordered("R", 14, "L", null, "EB", ordered("left", 7, "right", 4.0)));
        summary.setNote("추가로 볼 것");
        doc.setSummary(summary);

        var report = new ExamDocument.Report();
        report.setText("해석 본문");
        doc.setReport(report);

        Map<String, Object> p = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                (org.springframework.web.client.RestClient) null).payload(doc);

        assertEquals("내담자 코드: C-7    내담자: 홍길동    검사일: 2026-12-13    진행 단계: 보고서 작성", p.get("info"));
        assertEquals(true, p.get("has_codes"));
        var row = new java.util.HashMap<>((Map<String, Object>) ((List<?>) p.get("responses")).getFirst());
        assertTrue(String.valueOf(row.remove("image_b64")).startsWith("iVBOR"), "카드 그림(PNG)");
        assertEquals(Map.of("no", 1, "card", "I", "response", "나비", "inquiry", "날개 모양이요",
                "codes", "Wo 1 Fo A P 1.0 (확정 전)"), row);
        assertEquals(List.of(
                Map.of("label", "반응영역", "pairs", true,
                        "rows", List.of(List.of("Zf", "3"), List.of("DQ +", "1"))),
                Map.of("label", "형태질", "pairs", false, "head", List.of("", "FQx", "MQual"),
                        "rows", List.of(List.of("+", "1", "0"), List.of("o", "2", "4"))),
                Map.of("label", "결정인", "pairs", true,
                        "rows", List.of(List.of("혼합", "없음"), List.of("M", "5"), List.of("(2)", "6"))),
                Map.of("label", "핵심 (Core)", "pairs", true,
                        "rows", List.of(List.of("R", "14"), List.of("L", "-"), List.of("EB", "7:4")))
        ), ((List<Map<String, Object>>) p.get("sections")).stream()
                .map(section -> {
                    var copy = new java.util.HashMap<>(section);
                    copy.put("rows", ((List<?>) copy.get("rows")).stream()
                            .map(r -> List.copyOf((java.util.Collection<?>) r)).toList());
                    return copy;
                }).toList());
        assertEquals("※ 추가로 볼 것", p.get("summary_note"));
        assertEquals("해석 본문", p.get("report"));
    }

    private static Map<String, Object> ordered(Object... pairs) {
        var map = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    @Test
    void cardDirectionIsSentWithTheCard() {
        ExamDocument doc = new ExamDocument();
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard("I");
        r.setRotation("v");
        doc.getResponses().add(r);

        Map<String, Object> p = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")), (org.springframework.web.client.RestClient) null).payload(doc);

        assertEquals("I ∨", ((List<Map<String, Object>>) p.get("responses")).getFirst().get("card"));
    }
}
