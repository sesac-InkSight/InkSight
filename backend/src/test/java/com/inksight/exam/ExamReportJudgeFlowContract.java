package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 보고서 평가 API(#97): 요청 → 평가 서버(로컬 모의) → DB 이력까지. 유료 호출은 없다 */
@ExtendWith(OutputCaptureExtension.class)
abstract class ExamReportJudgeFlowContract extends ExamReportTestSupport {
    static final String SECRET = "합성 비밀 문장";

    static final String RESULT = """
            {"metadata":{"report_version":"v16","judge_model":"gpt-6.1-terra","judge_prompt_version":"v5",
              "judge_prompt_fingerprint":"575a79729872","llm_call_attempts":1,"elapsed_seconds":12.3456,
              "usage":{"input_tokens":1200,"uncached_input_tokens":1000,"output_tokens":300,"cached_tokens":200,
                "total_tokens":1500,"estimated_cost_usd":0.0123456}},
             "deterministic_evaluation":{"required_evidence_check":{"passed":true}},
             "judge_evaluation":{"strengths":["합성 비밀 문장"]},
             "score_summary":{"clinical":{"normalized_score":96.88},"writing_quality":{"normalized_score":43.75}},
             "review_status":{"additional_review_required":true,"critical_issue_count":2,"clinical_review_required":true}}
            """;

    private record Reply(int status, String body) {}

    private static HttpServer server;
    private static volatile Callable<Reply> reply;
    private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();

    @DynamicPropertySource
    static void judgeServer(DynamicPropertyRegistry registry) {
        registry.add("inksight.ai.server-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
        registry.add("inksight.ai.server-token", () -> "synthetic-internal-token");
    }

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/internal/reports/judge", ex -> {
            JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
            REQUESTS.add(body);
            Reply r;
            try {
                r = "synthetic-internal-token".equals(ex.getRequestHeaders().getFirst("X-Internal-Token"))
                        ? reply.call() : new Reply(401, "{\"message\":\"no\"}");
            } catch (Exception e) {
                r = new Reply(500, "");
            }
            byte[] bytes = r.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(r.status(), bytes.length == 0 ? -1 : bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @BeforeEach
    void v16() {
        aiReturns("gpt-6.1-terra", "v16");
        REQUESTS.clear();
        reply = () -> new Reply(200, RESULT);
    }

    private static String path(long id) {
        return "/api/exams/" + id + "/report/judge";
    }

    private List<Map<String, Object>> history(long id) {
        return jdbc.queryForList("select j.* from exam_report_judge j join exam_report r on r.report_id = j.report_id"
                + " where r.exam_id = ? order by j.judge_id", id);
    }

    private int allHistory() {
        return jdbc.queryForObject("select count(*) from exam_report_judge", Integer.class);
    }

    private static String code(MockHttpServletResponse res) throws Exception {
        return JSON.readTree(res.getContentAsString()).path("code").asString();
    }

    // ---------- 성공 ----------

    @ParameterizedTest
    @ValueSource(strings = {"REPORT", "COMPLETE"})
    void evaluatesTheAiDraftAndStoresTheHistory(ExamState state) throws Exception {
        long id = reportExam();
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "임상심리사가 고친 최종본"));
        if (state == ExamState.COMPLETE) {
            ok("POST", "/api/exams/" + id + "/report/confirm", null);
        }
        Map<String, Object> report = row(id);
        String file = raw(id);

        JsonNode res = ok("POST", path(id), null);
        assertThat(res.propertyNames()).containsExactlyInAnyOrder("judgeId", "succeeded", "errorCode", "errorMessage");
        assertThat(res.get("succeeded").asBoolean()).isTrue();

        // 보낸 것: 최종본이 아니라 AI 초안, 저장된 근거, 확정한 요약표
        JsonNode sent = REQUESTS.getFirst();
        assertThat(sent.propertyNames()).containsExactlyInAnyOrder("examId", "summary", "content", "basis", "reportVersion");
        assertThat(sent.get("content").asString()).isEqualTo(DRAFT);
        assertThat(sent.get("reportVersion").asString()).isEqualTo("v16");
        assertThat(sent.get("basis")).isEqualTo(JSON.valueToTree(basis()));
        ObjectNode summary = (ObjectNode) fileJson(id).get("summary").deepCopy();
        summary.remove(List.of("summaryId", "examId", "note", "confirmed"));
        assertThat(sent.get("summary")).isEqualTo(summary);

        Map<String, Object> row = history(id).getFirst();
        assertThat(row.get("judge_id")).isEqualTo(res.get("judgeId").asLong());
        assertThat(row.get("status")).isEqualTo("SUCCEEDED");
        assertThat((BigDecimal) row.get("clinical_score")).isEqualByComparingTo("96.88");
        assertThat((BigDecimal) row.get("writing_score")).isEqualByComparingTo("43.75");
        assertThat(row.get("critical_issue_count")).isEqualTo(2);
        assertThat(row.get("judge_model")).isEqualTo("gpt-6.1-terra");
        assertThat(row.get("report_prompt_version")).isEqualTo("v16");
        assertThat(row.get("judge_prompt_version")).isEqualTo("v5");
        assertThat(row.get("judge_prompt_fingerprint")).isEqualTo("575a79729872");
        assertThat(row.get("input_tokens")).isEqualTo(1200L);
        assertThat(row.get("output_tokens")).isEqualTo(300L);
        assertThat((BigDecimal) row.get("estimated_cost_usd")).isEqualByComparingTo("0.012346");
        assertThat((BigDecimal) row.get("elapsed_seconds")).isEqualByComparingTo("12.346");
        // 암호화
        for (String c : List.of("evaluated_content", "result")) {
            assertThat((String) row.get(c)).as(c).startsWith("enc:v1:");
        }
        assertThat(crypto.decrypt((String) row.get("evaluated_content"))).isEqualTo(DRAFT);
        assertThat(JSON.readTree(crypto.decrypt((String) row.get("result")))).isEqualTo(JSON.readTree(RESULT));
        assertThat(row.toString()).doesNotContain(SECRET, "합성 AI 초안");

        // 조회. 두 점수를 합친 값은 없다
        JsonNode item = ok("GET", path(id), null).get(0);
        assertThat(item.get("clinicalScore").asDouble()).isEqualTo(96.88);
        assertThat(item.get("writingScore").asDouble()).isEqualTo(43.75);
        assertThat(item.get("additionalReviewRequired").asBoolean()).isTrue();
        assertThat(item.get("result")).isEqualTo(JSON.readTree(RESULT));
        assertThat(item.propertyNames()).noneMatch(n -> n.matches("(?i).*(total|overall|evaluatedContent).*"));

        assertThat(row(id)).as("보고서는 바뀌지 않는다").isEqualTo(report);
        assertThat(raw(id)).isEqualTo(file);
        assertThat(state(id)).isEqualTo(state);
    }

    @Test
    void everyRunIsKeptNewestFirst() throws Exception {
        long id = reportExam();
        assertThat(ok("GET", path(id), null)).isEmpty();
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int n = i;
            reply = () -> n == 1 ? new Reply(502, "{\"error\":{\"code\":\"JUDGE_LLM_CALL_FAILED\"}}") : new Reply(200, RESULT);
            ids.addFirst(ok("POST", path(id), null).get("judgeId").asLong());
        }
        JsonNode all = ok("GET", path(id), null);
        assertThat(all.valueStream().map(x -> x.get("judgeId").asLong()).toList()).isEqualTo(ids);
        assertThat(all.valueStream().map(x -> x.get("status").asString()).toList())
                .containsExactly("SUCCEEDED", "FAILED", "SUCCEEDED");
    }

    @Test
    void makingEditingAndConfirmingAReportNeverCallsTheJudge() throws Exception {
        long id = completeExam("수정한 본문");
        ok("POST", "/api/exams/" + id + "/report/reopen", null);
        ok("GET", path(id), null);
        assertThat(REQUESTS).isEmpty();
        assertThat(history(id)).isEmpty();
    }

    // ---------- 실패도 이력에 남는다 ----------

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            503 | {"error":{"code":"QUOTA_EXCEEDED","message":"합성 비밀 문장"},"metadata":{"judge_model":"gpt-6.1-terra","elapsed_seconds":1.5}} | QUOTA_EXCEEDED
            502 | {"error":{"code":"JUDGE_LLM_CALL_FAILED","message":"합성 비밀 문장"}} | JUDGE_LLM_CALL_FAILED
            502 | {"error":{"code":"JUDGE_OUTPUT_CHECK_FAILED"},"metadata":{"usage":{"input_tokens":7,"output_tokens":8}}} | JUDGE_OUTPUT_CHECK_FAILED
            422 | {"error":{"code":"INVALID_JUDGE_EVIDENCE"},"metadata":{"unresolved_paths":["core.EA"]}} | INVALID_JUDGE_EVIDENCE
            401 | {"message":"합성 비밀 문장"} | AI_SERVER_AUTH_FAILED
            500 | 합성 비밀 문장 sk-synthetic | JUDGE_SERVER_ERROR
            500 | {"error":{"code":{"a":"합성 비밀 문장"}}} | JUDGE_SERVER_ERROR
            500 | {"error":{"code":"합성 비밀 문장"}} | JUDGE_SERVER_ERROR
            200 | {"judge_evaluation":"합성 비밀 문장"} | INVALID_JUDGE_RESPONSE
            200 | {"metadata":{"report_version":{"x":1},"judge_model":[]}} | INVALID_JUDGE_RESPONSE
            200 | [1] | INVALID_JUDGE_RESPONSE
            200 | 합성 비밀 문장 | JUDGE_RESPONSE_FAILED
            """)
    void failuresAreRecordedWithoutLeaking(int status, String body, String expected, CapturedOutput output) throws Exception {
        long id = reportExam();
        reply = () -> new Reply(status, body);
        JsonNode res = ok("POST", path(id), null);
        assertThat(res.get("succeeded").asBoolean()).isFalse();
        assertThat(res.get("errorCode").asString()).isEqualTo(expected);
        Map<String, Object> row = history(id).getFirst();
        assertThat(row.get("status")).isEqualTo("FAILED");
        assertThat(row.get("error_code")).isEqualTo(expected);
        assertThat((String) row.get("error_message")).startsWith("enc:v1:");
        assertThat(row.get("clinical_score")).isNull();
        assertThat(row.get("writing_score")).isNull();
        String visible = res + ok("GET", path(id), null).toString();
        assertThat(visible).doesNotContain(SECRET, "sk-synthetic");
        assertThat(output.getAll()).contains("code=" + expected).doesNotContain(SECRET, "sk-synthetic", "synthetic-internal-token",
                "합성 AI 초안");
        if (expected.equals("QUOTA_EXCEEDED")) {
            assertThat(row.get("judge_model")).isEqualTo("gpt-6.1-terra");
            assertThat(row.get("input_tokens")).as("모르는 사용량은 0이 아니라 비운다").isNull();
        }
        if (expected.equals("JUDGE_OUTPUT_CHECK_FAILED")) {
            assertThat(row.get("input_tokens")).isEqualTo(7L);
        }
    }

    @Test
    void metadataThatDoesNotFitIsLeftEmpty() throws Exception {
        long id = reportExam();
        reply = () -> new Reply(502, JSON.writeValueAsString(Map.of("error", Map.of("code", "INVALID_USAGE"), "metadata",
                Map.of("judge_model", "m".repeat(61), "elapsed_seconds", 1e30, "usage", Map.of("input_tokens", -1)))));
        assertThat(ok("POST", path(id), null).get("errorCode").asString()).isEqualTo("INVALID_USAGE");
        Map<String, Object> row = history(id).getFirst();
        assertThat(row.get("judge_model")).isNull();
        assertThat(row.get("elapsed_seconds")).isNull();
        assertThat(row.get("input_tokens")).isNull();
    }

    // ---------- 평가할 수 없는 검사 ----------

    @Test
    void unavailableReportsAreRefusedBeforeTheCall() throws Exception {
        long noReport = summaryExam();
        aiReturns("gpt-6.1-terra", "v14");
        long old = reportExam();
        aiReturns("gpt-6.1-terra", "v16");
        long recoding = reportExam();
        ok("POST", "/api/exams/" + recoding + "/coding/reopen", null);
        long noBasis = reportExam();
        ExamDocument doc = exams.get(noBasis);
        doc.getReport().setBasis(Map.of());
        exams.save(doc);
        for (long id : new long[] {noReport, old, recoding, noBasis}) {
            MockHttpServletResponse res = call(owner, "POST", path(id), null);
            assertThat(res.getStatus()).isEqualTo(409);
            assertThat(code(res)).isEqualTo("JUDGE_NOT_AVAILABLE");
            assertThat(history(id)).isEmpty();
        }
        assertThat(status("POST", path(987_654_321L), null)).isEqualTo(404);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void onlyTheOwnerCanRunOrRead() throws Exception {
        long id = reportExam();
        ok("POST", path(id), null);
        String other = signUp();
        for (String method : List.of("POST", "GET")) {
            MockHttpServletResponse res = call(other, method, path(id), null);
            assertThat(res.getStatus()).isEqualTo(403);
            assertThat(res.getContentAsString()).doesNotContain(SECRET, "96.88");
            assertThat(call(null, method, path(id), null).getStatus()).isEqualTo(401);
        }
        assertThat(REQUESTS).hasSize(1);
        assertThat(history(id)).hasSize(1);
        // 서비스도 스스로 확인한다(로그인 정보 없이 직접 부르면 거절)
        assertThatThrownBy(() -> judgeStorage.snapshot(id)).isInstanceOf(com.inksight.common.ApiException.class);
        assertThatThrownBy(() -> judgeStorage.findHistory(id)).isInstanceOf(com.inksight.common.ApiException.class);
    }

    @org.springframework.beans.factory.annotation.Autowired ExamReportJudgeStorage judgeStorage;

    // ---------- 동시 요청과 평가 도중의 변경 ----------

    @FunctionalInterface
    private interface Work {
        void run() throws Exception;
    }

    /** 평가 서버가 응답하기 전에 during을 실행하고, 평가 요청의 응답을 돌려준다 */
    private MockHttpServletResponse whileEvaluating(long id, Work during) throws Exception {
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Callable<Reply> normal = reply;
        reply = () -> {
            arrived.countDown();
            go.await(30, TimeUnit.SECONDS);
            return normal.call();
        };
        CompletableFuture<MockHttpServletResponse> res = CompletableFuture.supplyAsync(() -> {
            try {
                return call(owner, "POST", path(id), null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            assertThat(arrived.await(30, TimeUnit.SECONDS)).isTrue();
            during.run();
        } finally {
            go.countDown();
            reply = normal;
        }
        return res.get(30, TimeUnit.SECONDS);
    }

    @Test
    void theCallHoldsNoConnectionOrLockAndDuplicatesAreRefused() throws Exception {
        long id = reportExam();
        long other = reportExam();
        HikariDataSource pool = jdbc.getDataSource().unwrap(HikariDataSource.class);
        MockHttpServletResponse res = whileEvaluating(id, () -> {
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            MockHttpServletResponse twice = call(owner, "POST", path(id), null);
            assertThat(twice.getStatus()).isEqualTo(409);
            assertThat(code(twice)).isEqualTo("JUDGE_ALREADY_RUNNING");
            ok("PUT", "/api/exams/" + id + "/report", Map.of("text", "평가 중에 고친 최종본")); // 잠겨 있으면 여기서 멈춘다
            ok("GET", path(id), null);
            assertThat(status("GET", path(other), null)).isEqualTo(200);
        });
        assertThat(res.getStatus()).as("최종본 수정은 평가 입력이 아니다").isEqualTo(200);
        assertThat(REQUESTS).hasSize(1);
        assertThat(history(id)).hasSize(1);
        assertThat(reports.find(id).orElseThrow().getText()).isEqualTo("평가 중에 고친 최종본");
        ok("POST", path(id), null); // 끝나면 다시 할 수 있다
        assertThat(history(id)).hasSize(2);
    }

    @Test
    void manyRequestsAtOnceEvaluateOnce() throws Exception {
        long id = reportExam();
        List<Integer> codes = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            MockHttpServletResponse first = whileEvaluating(id, () -> {
                List<Callable<Integer>> jobs = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    jobs.add(() -> call(owner, "POST", path(id), null).getStatus());
                }
                for (var f : pool.invokeAll(jobs)) {
                    codes.add(f.get());
                }
            });
            assertThat(first.getStatus()).isEqualTo(200);
        }
        assertThat(codes).hasSize(8).containsOnly(409);
        assertThat(REQUESTS).hasSize(1);
        assertThat(history(id)).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"deleted,true", "deleted,false", "recreated,true", "recreated,false", "recoding,true",
            "basis,true", "summary,true", "draft,true", "version,true"})
    void resultsForChangedInputAreDiscarded(String change, boolean success) throws Exception {
        long id = reportExam();
        if (!success) {
            reply = () -> new Reply(502, "{\"error\":{\"code\":\"JUDGE_LLM_CALL_FAILED\"}}");
        }
        String base = "/api/exams/" + id;
        MockHttpServletResponse res = whileEvaluating(id, () -> {
            switch (change) {
                case "deleted" -> ok("POST", base + "/summary/reopen", null);
                case "recreated" -> { // 내용은 완전히 같고 보고서만 새것이다
                    ok("POST", base + "/summary/reopen", null);
                    ok("POST", base + "/summary/confirm", null);
                }
                case "recoding" -> ok("POST", base + "/coding/reopen", null);
                default -> new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    ExamDocument doc = exams.get(id);
                    switch (change) {
                        case "basis" -> doc.getReport().getBasis().put("core / Lambda", "0.58");
                        case "summary" -> doc.getSummary().getCore().put("R", 99);
                        case "draft" -> doc.getReport().setAiDraft("다른 초안");
                        default -> doc.getReport().setPromptVersion("v17");
                    }
                    exams.save(doc);
                });
            }
        });
        assertThat(res.getStatus()).isEqualTo(409);
        assertThat(code(res)).isEqualTo("JUDGE_INPUT_CHANGED");
        assertThat(allHistory()).isZero();
        if (change.equals("recreated")) {
            reply = () -> new Reply(200, RESULT);
            ok("POST", path(id), null);
            assertThat(history(id)).hasSize(1);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void deletingTheExamDuringTheCallStoresNothing() throws Exception {
        long id = reportExam();
        MockHttpServletResponse res = whileEvaluating(id, () ->
                assertThat(status("DELETE", "/api/exams/" + id, null)).isEqualTo(204));
        assertThat(res.getStatus()).isEqualTo(404);
        assertThat(allHistory()).isZero();
    }

    // ---------- HTTP 상태 코드 계약 ----------
    // 200은 이력이 저장됐다는 뜻이다. 이력이 없으면 200이 아니며, 오류 응답에는 succeeded가 없다

    private void assertError(MockHttpServletResponse res, int status, String code) throws Exception {
        assertThat(res.getStatus()).isEqualTo(status);
        JsonNode body = JSON.readTree(res.getContentAsString());
        assertThat(body.get("status").asInt()).isEqualTo(status);
        assertThat(body.get("success").asBoolean()).isFalse();
        assertThat(body.get("message").asString()).isNotBlank().doesNotContain("Exception", "SQL", "exam_report_judge");
        assertThat(body.path("code").isNull() ? null : body.path("code").asString()).isEqualTo(code);
        assertThat(body.has("succeeded")).isFalse();
        assertThat(body.has("judgeId")).isFalse();
    }

    @Test
    void okAlwaysMeansTheHistoryWasStored() throws Exception {
        long id = reportExam();
        for (boolean success : new boolean[] {true, false}) {
            reply = () -> success ? new Reply(200, RESULT) : new Reply(503, "{\"error\":{\"code\":\"QUOTA_EXCEEDED\"}}");
            JsonNode res = ok("POST", path(id), null);
            assertThat(res.get("succeeded").asBoolean()).isEqualTo(success);
            assertThat(res.get("errorCode").isNull()).isEqualTo(success);
            assertThat(res.get("errorMessage").isNull()).isEqualTo(success);
            assertThat(jdbc.queryForObject("select status from exam_report_judge where judge_id = ?", String.class,
                    res.get("judgeId").asLong())).isEqualTo(success ? "SUCCEEDED" : "FAILED");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "GET"})
    void requestAndPermissionErrorsAreNot200(String method) throws Exception {
        long id = reportExam();
        assertError(call(owner, method, "/api/exams/abc/report/judge", null), 400, null);
        assertError(call(owner, method, "/api/exams/99999999999999999999/report/judge", null), 400, null);
        assertError(call(null, method, path(id), null), 401, null);
        assertError(call(signUp(), method, path(id), null), 403, null);
        assertError(call(owner, method, path(987_654_321L), null), 404, null);
        assertThat(REQUESTS).isEmpty();
        assertThat(allHistory()).isZero();
    }

    @Test
    void aRequestWithoutACsrfTokenIsForbidden() throws Exception {
        long id = reportExam();
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path(id))
                .session(session(owner))).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(REQUESTS).isEmpty();
    }

    @Test
    void conflictsAre409WithACode() throws Exception {
        assertError(call(owner, "POST", path(summaryExam()), null), 409, "JUDGE_NOT_AVAILABLE");
        long id = reportExam();
        MockHttpServletResponse changed = whileEvaluating(id, () -> {
            assertError(call(owner, "POST", path(id), null), 409, "JUDGE_ALREADY_RUNNING");
            ok("POST", "/api/exams/" + id + "/summary/reopen", null);
        });
        assertError(changed, 409, "JUDGE_INPUT_CHANGED");
        assertThat(allHistory()).isZero();
    }

    /** 평가(유료 호출)는 끝났는데 DB에 쓰지 못한다. 성공한 평가든 실패한 평가든 200이 아니다 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailedSaveIs500AndLogsOnlyTheUsage(boolean success, CapturedOutput output) throws Exception {
        long id = reportExam();
        if (!success) {
            reply = () -> new Reply(502, "{\"error\":{\"code\":\"JUDGE_OUTPUT_CHECK_FAILED\"},\"metadata\":"
                    + JSON.readTree(RESULT).get("metadata") + "}");
        }
        jdbc.execute("alter table exam_report_judge rename to exam_report_judge_away");
        try {
            assertError(call(owner, "POST", path(id), null), 500, "JUDGE_SAVE_FAILED");
        } finally {
            jdbc.execute("alter table exam_report_judge_away rename to exam_report_judge");
        }
        assertThat(REQUESTS).hasSize(1);
        assertThat(allHistory()).isZero();
        assertThat(output.getAll()).contains("보고서 평가 이력 저장 실패: examId=" + id)
                .contains("model=gpt-6.1-terra, inputTokens=1200, outputTokens=300, estimatedCostUsd=0.012346")
                .doesNotContain(SECRET, "합성 AI 초안", "96.88");
        assertThat(ok("POST", path(id), null).get("succeeded").asBoolean()).as("잠금이 풀려 다시 할 수 있다").isEqualTo(success);
    }

    // ---------- 버린 평가의 비용 ----------

    @ParameterizedTest
    @CsvSource({"changed,409", "deleted,404"})
    void discardedRunsLogOnlyTheirUsage(String change, int status, CapturedOutput output) throws Exception {
        long id = reportExam();
        MockHttpServletResponse res = whileEvaluating(id, () -> {
            if (change.equals("changed")) {
                ok("POST", "/api/exams/" + id + "/summary/reopen", null);
            } else {
                assertThat(status("DELETE", "/api/exams/" + id, null)).isEqualTo(204);
            }
        });
        assertThat(res.getStatus()).isEqualTo(status);
        assertThat(allHistory()).isZero();
        assertThat(output.getAll()).contains("보고서 평가 결과를 저장하지 않음: examId=" + id + ", status=" + status)
                .contains("model=gpt-6.1-terra, inputTokens=1200, outputTokens=300, estimatedCostUsd=0.012346")
                .doesNotContain(SECRET, "합성 AI 초안", "96.88");
    }

    @Test
    void usageForLogNeverCarriesText() {
        assertThat(ExamReportJudgeStorage.usageForLog(null))
                .isEqualTo("model=null, inputTokens=null, outputTokens=null, estimatedCostUsd=null");
        assertThat(ExamReportJudgeStorage.usageForLog(JSON.valueToTree(Map.of("judge_model", SECRET, "note", SECRET,
                "usage", Map.of("input_tokens", SECRET, "output_tokens", -1, "estimated_cost_usd", SECRET)))))
                .isEqualTo("model=null, inputTokens=null, outputTokens=null, estimatedCostUsd=null");
    }

    // ---------- 함께 지워진다 ----------

    @ParameterizedTest
    @ValueSource(strings = {"report", "exam", "account"})
    void historyIsDeletedWithItsOwner(String target) throws Exception {
        String first = owner;
        owner = signUp();
        long kept = reportExam();
        ok("POST", path(kept), null);
        String second = owner;
        owner = first;
        long id = reportExam();
        ok("POST", path(id), null);
        ok("POST", path(id), null);
        assertThat(allHistory()).isEqualTo(3);
        switch (target) {
            case "report" -> ok("POST", "/api/exams/" + id + "/summary/reopen", null);
            case "exam" -> {
                assertThat(status("DELETE", "/api/exams/" + id, null)).isEqualTo(204);
                assertThat(status("DELETE", "/api/trash/" + id, null)).isEqualTo(204);
            }
            default -> assertThat(status("DELETE", "/api/account/withdraw", Map.of("password", "test1234"))).isEqualTo(200);
        }
        assertThat(allHistory()).as("다른 계정의 이력만 남는다").isEqualTo(1);
        owner = second;
        assertThat(ok("GET", path(kept), null)).hasSize(1);
    }
}
