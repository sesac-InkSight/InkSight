package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** 보고서 생성부터 삭제까지 API로 돌리며 DB(exam_report)와 검사 JSON 파일을 함께 확인한다(#97) */
abstract class ExamReportFlowContract extends ExamReportTestSupport {

    private static final List<String> REPORT_KEYS =
            List.of("aiDraft", "text", "basis", "confirmed", "aiModel", "promptVersion");

    /** 한글 파일은 AI 서버(POST /report/hwpx)가 그리므로 로컬 모의 서버로 대신하고, 보낸 내용을 확인한다 */
    private static final AtomicReference<String> HWPX_REQUEST = new AtomicReference<>();
    private static HttpServer hwpxServer;

    @DynamicPropertySource
    static void hwpxServer(DynamicPropertyRegistry registry) {
        registry.add("inksight.ai.server-url", () -> "http://127.0.0.1:" + hwpxServer.getAddress().getPort());
    }

    @BeforeAll
    static void startHwpxServer() throws IOException {
        hwpxServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hwpxServer.createContext("/report/hwpx", ex -> {
            HWPX_REQUEST.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, 4);
            ex.getResponseBody().write("HWPX".getBytes(StandardCharsets.UTF_8));
            ex.close();
        });
        hwpxServer.start();
    }

    @AfterAll
    static void stopHwpxServer() {
        hwpxServer.stop(0);
    }

    private void assertFileHasNoReport(long id) throws Exception {
        String plain = crypto.decrypt(raw(id));
        assertThat(raw(id)).startsWith("enc:v1:");
        assertThat(JSON.readTree(plain).get("report").isNull()).isTrue();
        assertThat(plain).doesNotContain("합성 AI 초안", "수정한 본문", "Lambda\" : \"0.57", "report-v16");
    }

    // ---------- 생성 ----------

    @Test
    void creatingAReportStoresItInTheDatabaseOnly() throws Exception {
        long id = summaryExam();
        JsonNode summaryBefore = fileJson(id).get("summary");
        JsonNode res = ok("POST", "/api/exams/" + id + "/summary/confirm", null);

        assertThat(res.get("state").asString()).isEqualTo("REPORT");
        assertThat(res.get("report").propertyNames()).containsExactlyInAnyOrderElementsOf(REPORT_KEYS);
        assertThat(state(id)).isEqualTo(ExamState.REPORT);
        assertThat(count(id)).isEqualTo(1);
        Map<String, Object> row = row(id);
        for (String c : List.of("ai_draft", "text", "basis")) {
            assertThat((String) row.get(c)).as(c).startsWith("enc:v1:");
        }
        assertThat(crypto.decrypt((String) row.get("ai_draft"))).isEqualTo(DRAFT);
        assertThat(crypto.decrypt((String) row.get("text"))).isEqualTo(DRAFT);
        assertThat(row.get("ai_model")).isEqualTo("gpt-6.1-terra");
        assertThat(row.get("prompt_version")).isEqualTo("report-v16");
        assertFileHasNoReport(id);

        // 요약표는 그대로이고 확정 표시만 바뀐다
        JsonNode summaryAfter = fileJson(id).get("summary");
        for (String name : summaryBefore.propertyNames()) {
            if (!name.equals("confirmed")) {
                assertThat(summaryAfter.get(name)).as(name).isEqualTo(summaryBefore.get(name));
            }
        }
        assertThat(summaryAfter.get("confirmed").asBoolean()).isTrue();
        // 다시 조회해도 같은 보고서가 온다
        assertThat(analysis(id).get("report")).isEqualTo(res.get("report"));
    }

    // ---------- 보존, 수정, 확정, 다시 열기 ----------

    @Test
    void editingConfirmingAndReopeningKeepsTheAiOriginal() throws Exception {
        long id = reportExam();
        Object reportId = row(id).get("report_id");
        for (int i = 1; i <= 3; i++) {
            ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "수정한 본문 " + i));
            assertKept(id, reportId, "수정한 본문 " + i, false, ExamState.REPORT);
        }
        ok("POST", "/api/exams/" + id + "/report/confirm", null);
        assertKept(id, reportId, "수정한 본문 3", true, ExamState.COMPLETE);
        ok("POST", "/api/exams/" + id + "/report/reopen", null);
        assertKept(id, reportId, "수정한 본문 3", false, ExamState.REPORT);
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "다시 수정한 본문"));
        ok("POST", "/api/exams/" + id + "/report/confirm", null);
        assertKept(id, reportId, "다시 수정한 본문", true, ExamState.COMPLETE);
    }

    private void assertKept(long id, Object reportId, String text, boolean confirmed, ExamState state) throws Exception {
        ExamDocument.Report r = reports.find(id).orElseThrow();
        assertThat(r.getAiDraft()).isEqualTo(DRAFT);
        assertThat(r.getText()).isEqualTo(text);
        assertThat(r.getBasis()).containsExactlyEntriesOf(basis());
        assertThat(r.getAiModel()).isEqualTo("gpt-6.1-terra");
        assertThat(r.getPromptVersion()).isEqualTo("report-v16");
        assertThat(r.isConfirmed()).isEqualTo(confirmed);
        assertThat(state(id)).isEqualTo(state);
        assertThat(row(id).get("report_id")).isEqualTo(reportId);
        assertFileHasNoReport(id);
        JsonNode api = analysis(id);
        assertThat(api.get("state").asString()).isEqualTo(state.name());
        assertThat(api.get("report").get("text").asString()).isEqualTo(text);
        assertThat(api.get("responses")).hasSize(10);
        assertThat(api.get("summary").isNull()).isFalse();
    }

    @Test
    void wrongStepsAreRefusedAndChangeNothing() throws Exception {
        long id = reportExam();
        String base = "/api/exams/" + id;
        Map<String, Object> before = row(id);
        assertThat(status("POST", base + "/report/reopen", null)).isEqualTo(409);
        assertThat(status("POST", base + "/summary/confirm", null)).isEqualTo(409);
        assertThat(row(id)).isEqualTo(before);

        ok("PUT", base + "/report", Map.of("text", "   "));
        assertThat(status("POST", base + "/report/confirm", null)).isEqualTo(400);
        assertThat(state(id)).isEqualTo(ExamState.REPORT);

        ok("PUT", base + "/report", Map.of("text", "수정한 본문"));
        ok("POST", base + "/report/confirm", null);
        Map<String, Object> done = row(id);
        assertThat(status("PUT", base + "/report", Map.of("text", "막혀야 한다"))).isEqualTo(409);
        assertThat(status("POST", base + "/report/confirm", null)).isEqualTo(409);
        assertThat(row(id)).isEqualTo(done);

        long noReport = summaryExam();
        assertThat(status("PUT", "/api/exams/" + noReport + "/report", Map.of("text", "x"))).isEqualTo(409);
        assertThat(count(noReport)).isZero();
    }

    @Test
    void longReportSurvivesTheRoundTrip() throws Exception {
        long id = reportExam();
        String text = "가나다라마바사 😀\n".repeat(10_000);
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", text));
        assertThat(analysis(id).get("report").get("text").asString()).isEqualTo(text);
    }

    // ---------- 앞 단계로 돌아가기 ----------

    @ParameterizedTest
    @CsvSource({"REPORT,/summary/reopen,SUMMARY", "COMPLETE,/summary/reopen,SUMMARY",
            "REPORT,/record/reopen,EXAMINATION", "COMPLETE,/record/reopen,EXAMINATION"})
    void goingBackDeletesOnlyThisReport(ExamState from, String path, ExamState to) throws Exception {
        long other = reportExam();
        long id = from == ExamState.COMPLETE ? completeExam("수정한 본문") : reportExam();
        JsonNode res = ok("POST", "/api/exams/" + id + path, null);
        assertThat(res.get("report").isNull()).isTrue();
        assertThat(count(id)).isZero();
        assertThat(state(id)).isEqualTo(to);
        assertThat(analysis(id).get("report").isNull()).isTrue();
        assertThat(fileJson(id).get("summary").isNull()).isEqualTo(to == ExamState.EXAMINATION);
        assertThat(count(other)).isEqualTo(1);
    }

    @Test
    void reportCanBeMadeAgainAfterGoingBack() throws Exception {
        long id = completeExam("수정한 본문");
        ok("POST", "/api/exams/" + id + "/summary/reopen", null);
        aiReturns("gpt-6.1-next", "report-v17");
        ok("POST", "/api/exams/" + id + "/summary/confirm", null);
        assertThat(count(id)).isEqualTo(1);
        ExamDocument.Report r = reports.find(id).orElseThrow();
        assertThat(r.getText()).isEqualTo(DRAFT);
        assertThat(r.getAiModel()).isEqualTo("gpt-6.1-next");
        assertThat(r.getPromptVersion()).isEqualTo("report-v17");
        assertThat(r.isConfirmed()).isFalse();
    }

    @Test
    void goingBackToCodingKeepsTheReportUntilCodesAreConfirmedAgain() throws Exception {
        long id = completeExam("수정한 본문");
        ok("POST", "/api/exams/" + id + "/coding/reopen", null);
        assertThat(state(id)).isEqualTo(ExamState.ENCODING);
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("수정한 본문");
        assertThat(reports.find(id).orElseThrow().isConfirmed()).isFalse();
        assertFileHasNoReport(id);
        ok("POST", "/api/exams/" + id + "/coding/confirm", null);
        assertThat(state(id)).isEqualTo(ExamState.SUMMARY);
        assertThat(count(id)).isZero();
    }

    // ---------- 검사 삭제, 이름 변경 ----------

    @Test
    void deletingTheExamCascadesToItsReportOnly() throws Exception {
        long other = reportExam();
        long id = completeExam("수정한 본문");
        String file = fileName(id);
        assertThat(status("DELETE", "/api/exams/" + id, null)).isEqualTo(204);
        assertThat(status("DELETE", "/api/trash/" + id, null)).isEqualTo(204);
        assertThat(files.existsById(id)).isFalse();
        assertThat(count(id)).isZero();
        assertThat(storage.exists(file)).isFalse();
        assertThat(count(other)).isEqualTo(1);
        assertThat(analysis(other).get("report").get("text").asString()).isEqualTo(DRAFT);
    }

    @Test
    void renamingTheClientKeepsTheReport() throws Exception {
        long id = completeExam("수정한 본문");
        ok("PATCH", "/api/exams/" + id + "/client-name", Map.of("clientName", "합성이름"));
        assertThat(analysis(id).get("report").get("text").asString()).isEqualTo("수정한 본문");
        assertFileHasNoReport(id);
    }

    // ---------- 실패와 일관성 ----------

    @Test
    void databaseFailureOnCreateLeavesEverythingAsItWas() throws Exception {
        long id = summaryExam();
        String before = raw(id);
        aiReturns("m".repeat(61), "report-v16"); // ai_model varchar(60)을 넘겨 실제 DB 오류를 낸다
        assertThat(status("POST", "/api/exams/" + id + "/summary/confirm", null)).isEqualTo(500);
        assertThat(count(id)).isZero();
        assertThat(state(id)).isEqualTo(ExamState.SUMMARY);
        assertThat(raw(id)).isEqualTo(before);

        aiReturns("gpt-6.1-terra", "report-v16");
        ok("POST", "/api/exams/" + id + "/summary/confirm", null);
        assertThat(count(id)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /summary/confirm", "PUT /report", "POST /report/confirm", "POST /report/reopen",
            "POST /summary/reopen", "POST /record/reopen", "POST /coding/reopen"})
    void fileWriteFailureRollsTheDatabaseBack(String action) throws Exception {
        long id = examFor(action);
        String fileBefore = raw(id);
        ExamState stateBefore = state(id);
        List<Map<String, Object>> rowBefore = jdbc.queryForList("select * from exam_report where exam_id = ?", id);
        failFileWrites();
        assertThat(run(id, action)).isEqualTo(500);
        healStorage();
        assertThat(jdbc.queryForList("select * from exam_report where exam_id = ?", id)).isEqualTo(rowBefore);
        assertThat(state(id)).isEqualTo(stateBefore);
        assertThat(raw(id)).isEqualTo(fileBefore);
        assertThat(run(id, action)).as("다시 시도하면 된다").isEqualTo(200);
    }

    /** 파일이 먼저 써진 뒤 커밋이 실패하는 경우. 보고서도 파일의 요약표도 그대로여야 한다 */
    @ParameterizedTest
    @ValueSource(strings = {"POST /summary/confirm", "PUT /report", "POST /report/confirm", "POST /report/reopen",
            "POST /summary/reopen", "POST /record/reopen", "POST /coding/reopen"})
    void commitFailureKeepsTheReportAndState(String action) throws Exception {
        long id = examFor(action);
        ExamState stateBefore = state(id);
        String fileBefore = raw(id);
        List<Map<String, Object>> rowBefore = jdbc.queryForList("select * from exam_report where exam_id = ?", id);
        failCommitAfterFileWrite();
        assertThat(run(id, action)).isEqualTo(500);
        healStorage();
        assertThat(jdbc.queryForList("select * from exam_report where exam_id = ?", id)).isEqualTo(rowBefore);
        assertThat(state(id)).isEqualTo(stateBefore);
        assertThat(raw(id)).isEqualTo(fileBefore);
        assertThat(analysis(id).get("state").asString()).isEqualTo(stateBefore.name());
        assertThat(run(id, action)).as("다시 시도하면 된다").isEqualTo(200);
    }

    private long examFor(String action) throws Exception {
        return switch (action) {
            case "POST /summary/confirm" -> summaryExam();
            case "POST /report/reopen" -> completeExam("수정한 본문");
            default -> reportExam();
        };
    }

    private int run(long id, String action) throws Exception {
        String[] a = action.split(" ");
        return status(a[0], "/api/exams/" + id + a[1], a[0].equals("PUT") ? Map.of("text", "수정한 본문") : null);
    }

    // ---------- 내려받기 ----------

    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "COMPLETE"})
    void downloadsContainTheEditedReport(ExamState step) throws Exception {
        long id = reportExam();
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "수정한 본문 내려받기 확인"));
        if (step == ExamState.COMPLETE) {
            ok("POST", "/api/exams/" + id + "/report/confirm", null);
        }
        MockHttpServletResponse docx = call(owner, "GET", "/api/exams/" + id + "/report.docx", null);
        assertThat(docx.getStatus()).isEqualTo(200);
        assertThat(docx.getContentType()).contains("wordprocessingml.document");
        assertThat(docx.getHeader("Content-Disposition")).contains("attachment").contains(".docx");
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(docx.getContentAsByteArray()));
                XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            assertThat(x.getText()).contains("수정한 본문 내려받기 확인").doesNotContain("합성 AI 초안");
        }
        MockHttpServletResponse hwpx = call(owner, "GET", "/api/exams/" + id + "/report.hwpx", null);
        assertThat(hwpx.getStatus()).isEqualTo(200);
        assertThat(hwpx.getContentType()).contains("application/vnd.hancom.hwpx");
        assertThat(hwpx.getContentAsString()).isEqualTo("HWPX");
        assertThat(JSON.readTree(HWPX_REQUEST.get()).get("report").asString()).isEqualTo("수정한 본문 내려받기 확인");
    }

    // ---------- 다른 사용자 ----------

    @Test
    void othersCannotReachTheReport() throws Exception {
        long id = completeExam("수정한 본문");
        Map<String, Object> before = row(id);
        String file = raw(id);
        String other = signUp();
        String base = "/api/exams/" + id;
        for (String a : List.of("GET /report.docx", "GET /report.hwpx", "PUT /report", "POST /report/confirm",
                "POST /report/reopen", "POST /summary/confirm", "POST /summary/reopen", "POST /record/reopen",
                "POST /coding/reopen", "DELETE ")) {
            String[] p = a.split(" ", 2);
            Object body = p[0].equals("PUT") ? Map.of("text", "침입") : null;
            MockHttpServletResponse res = call(other, p[0], base + p[1], body);
            assertThat(res.getStatus()).as("다른 사용자 " + a).isEqualTo(403);
            assertThat(res.getContentAsString()).doesNotContain("수정한 본문");
            assertThat(call(null, p[0], base + p[1], body).getStatus()).as("비로그인 " + a).isEqualTo(401);
        }
        assertThat(call(other, "GET", "/api/analysis?examId=" + id, null).getStatus()).isEqualTo(403);
        assertThat(call(other, "GET", "/api/record?examId=" + id, null).getStatus()).isEqualTo(403);
        assertThat(row(id)).isEqualTo(before);
        assertThat(raw(id)).isEqualTo(file);
        assertThat(state(id)).isEqualTo(ExamState.COMPLETE);
        assertThat(status("PUT", "/api/exams/987654321/report", Map.of("text", "x"))).isEqualTo(404);
    }
}
