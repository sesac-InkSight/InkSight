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
    void wordAndHangulShowTheSameInfoAndFormQualityTable() throws Exception {
        var doc = new ExamDocument();
        doc.setClientCode("C-7");
        doc.setClientName("홍길동");
        doc.setExamDate("2026-12-13");
        var summary = new com.inksight.score.ExamSummaryDto();
        var fq = new java.util.LinkedHashMap<String, Object>();
        fq.put("FQx", new java.util.LinkedHashMap<>(Map.of("+", 1)));
        fq.put("MQual", new java.util.LinkedHashMap<>(Map.of("+", 2)));
        summary.setFq(fq);
        doc.setSummary(summary);
        var cards = new CardImageRenderer(Path.of("../frontend/public/cards"));
        String info = "내담자 코드: C-7    내담자: 홍길동    검사일: 2026-12-13    진행 단계: 기록 중";
        String note = "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.";

        var hangul = new HwpxExporter(cards, (org.springframework.web.client.RestClient) null).payload(doc);
        assertEquals(info, hangul.get("info"));
        assertEquals(note, hangul.get("draft_note"));
        assertEquals(Map.of("label", "형태질", "pairs", false, "head", List.of("", "FQx", "MQual"),
                "rows", List.of(List.of("+", "1", "2"))), ((List<?>) hangul.get("sections")).getFirst());

        try (var word = new org.apache.poi.xwpf.usermodel.XWPFDocument(
                new java.io.ByteArrayInputStream(new DocxExporter(cards).export(doc)))) {
            var texts = word.getParagraphs().stream().map(p -> p.getText()).toList();
            assertTrue(texts.contains(info) && texts.contains(note));
            assertEquals(List.of(List.of("", "FQx", "MQual"), List.of("+", "1", "2")),
                    word.getTables().getFirst().getRows().stream()
                            .map(row -> row.getTableCells().stream().map(c -> c.getText()).toList()).toList());
        }
    }

    @Test
    void aiServerErrorsAreExplained() throws Exception {
        assertServerAnswer(500, "한글(.hwpx) 파일을 만들지 못했습니다.");
        assertServerAnswer(422, "한글(.hwpx) 파일을 만들지 못했습니다.");
        assertServerAnswer(401, "AI 서버 인증에 실패했습니다. 백엔드와 AI 서버의 AI_SERVER_TOKEN이 같은지 확인해 주세요.");
        assertServerAnswer(200, "한글(.hwpx) 파일을 만들지 못했습니다."); // 내용 없는 성공 응답
    }

    @Test
    void missingServerUrlIsExplained() {
        var exporter = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                (org.springframework.web.client.RestClient) null);

        assertFailsWith(exporter, 503, "AI 서버가 설정되지 않아 한글(.hwpx) 파일을 만들 수 없습니다.");
    }

    /** 본문 없이 status 만 답하는 가짜 AI 서버를 띄워 안내를 확인한다 */
    private static void assertServerAnswer(int status, String message) throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        try {
            assertFailsWith(new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                    org.springframework.web.client.RestClient.create("http://127.0.0.1:" + server.getAddress().getPort())),
                    502, message);
        } finally {
            server.stop(0);
        }
    }

    private static void assertFailsWith(HwpxExporter exporter, int status, String message) {
        var error = org.junit.jupiter.api.Assertions.assertThrows(com.inksight.common.ApiException.class,
                () -> exporter.export(new ExamDocument()), message);
        assertEquals(status, error.getStatus().value(), message);
        assertEquals(message, error.getMessage());
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void timeoutIsLogged(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        // 접속은 받아 주지만 아무 답도 하지 않는 서버
        try (var silent = new java.net.ServerSocket(0)) {
            var factory = new org.springframework.http.client.JdkClientHttpRequestFactory();
            factory.setReadTimeout(java.time.Duration.ofMillis(300));
            var exporter = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                    org.springframework.web.client.RestClient.builder()
                            .baseUrl("http://127.0.0.1:" + silent.getLocalPort()).requestFactory(factory).build());

            org.junit.jupiter.api.Assertions.assertThrows(com.inksight.common.ApiException.class,
                    () -> exporter.export(new ExamDocument()));
        }

        assertTrue(output.getAll().contains("AI 서버 HWPX 연결 실패: HttpTimeoutException"), "시간 초과가 기록에 남아야 합니다");
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void connectionFailureIsLogged(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        int port;
        try (var socket = new java.net.ServerSocket(0)) {
            port = socket.getLocalPort(); // 닫고 나면 아무도 듣지 않는 포트
        }
        var exporter = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                org.springframework.web.client.RestClient.create("http://127.0.0.1:" + port));

        assertFailsWith(exporter, 502, "AI 서버에 연결하지 못했거나 시간 제한을 넘겼습니다.");

        assertTrue(output.getAll().contains("AI 서버 HWPX 연결 실패: ConnectException"), "원인 종류가 기록에 남아야 합니다");
    }

    @Test
    void cutOffDownloadIsReportedAsAiServerFailure() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 1000); // 1000바이트를 보내겠다고 하고 10바이트만 보낸 뒤 끊는다
            exchange.getResponseBody().write(new byte[10]);
            exchange.getResponseBody().flush();
            exchange.close();
        });
        server.start();
        try {
            var exporter = new HwpxExporter(new CardImageRenderer(Path.of("../frontend/public/cards")),
                    org.springframework.web.client.RestClient.create("http://127.0.0.1:" + server.getAddress().getPort()));

            var error = org.junit.jupiter.api.Assertions.assertThrows(com.inksight.common.ApiException.class,
                    () -> exporter.export(new ExamDocument()));

            assertEquals(org.springframework.http.HttpStatus.BAD_GATEWAY, error.getStatus());
            assertEquals("한글(.hwpx) 파일을 만들지 못했습니다.", error.getMessage());
        } finally {
            server.stop(0);
        }
    }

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
