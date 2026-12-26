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
