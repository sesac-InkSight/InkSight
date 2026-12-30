package com.inksight.exam;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.inksight.common.CryptoConverter;
import com.inksight.report.ReportAi;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 보고서 DB 연동(#97) 시험의 공통 준비. 보고서 AI는 가짜(유료 호출 없음), 계산기·암호화·파일·DB는 실제 것이다.
 * 하위 클래스가 H2와 MySQL을 고른다.
 */
@AutoConfigureMockMvc
abstract class ExamReportTestSupport {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String DRAFT = "합성 AI 초안입니다.\n둘째 줄 \"따옴표\" 😀";

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired ExamReportStorage reports;
    @Autowired ExamReportRepository rows;
    @Autowired CryptoConverter crypto;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean ExamStorage storage;
    @MockitoBean ReportAi ai;

    String owner;
    /** 계정별 실제 로그인 세션. 가입하면 바로 로그인된다 */
    private final Map<String, MockHttpSession> sessions = new HashMap<>();

    @BeforeEach
    void prepare() throws Exception {
        jdbc.update("delete from exam"); // 버려도 되는 시험 DB. 앞 시험의 검사가 이전 작업에 섞이지 않게 한다
        aiReturns("gpt-6.1-terra", "report-v16");
        owner = signUp();
    }

    static Map<String, String> basis() {
        Map<String, String> b = new LinkedHashMap<>();
        b.put("core / Lambda", "0.57");
        b.put("core / EB", "3 : 3.5");
        b.put("affect / Afr", "\"0.5\" \\ 참고");
        return b;
    }

    void aiReturns(String model, String version) {
        Mockito.doReturn(new ReportAi.Draft(DRAFT, basis(), model, version)).when(ai)
                .draft(Mockito.anyLong(), Mockito.anyMap());
    }

    String signUp() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        MockHttpSession session = new MockHttpSession();
        TestSecurityContextHolder.clearContext();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
        sessions.put(email, session);
        return email;
    }

    // ---------- HTTP ----------

    MockHttpServletResponse call(String who, String method, String path, Object body) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).with(csrf());
        if (who != null) {
            req.session(sessions.get(who));
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
        }
        TestSecurityContextHolder.clearContext();
        MockHttpServletResponse res = mvc.perform(req).andReturn().getResponse();
        res.setCharacterEncoding("UTF-8");
        return res;
    }

    MockHttpSession session(String who) {
        return sessions.get(who);
    }

    int status(String method, String path, Object body) throws Exception {
        return call(owner, method, path, body).getStatus();
    }

    JsonNode ok(String method, String path, Object body) throws Exception {
        MockHttpServletResponse res = call(owner, method, path, body);
        if (res.getStatus() != 200) {
            throw new AssertionError(method + " " + path + " -> " + res.getStatus() + " " + res.getContentAsString());
        }
        return JSON.readTree(res.getContentAsString());
    }

    JsonNode analysis(long id) throws Exception {
        return ok("GET", "/api/analysis?examId=" + id, null);
    }

    // ---------- 단계별 검사 ----------

    static ExamDocument.Response response(String card, String code) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard(card);
        r.setResponse("합성 반응 " + card);
        r.setInquiry("합성 질문 " + card);
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode(code);
        c.setCode(code);
        c.setConfirmed(true);
        c.setStatus("확정");
        r.setCoding(c);
        return r;
    }

    long summaryExam() throws Exception {
        long id = ok("POST", "/api/exams", Map.of("clientCode", "IT-" + System.nanoTime(), "examDate", "2026-12-24"))
                .get("id").asLong();
        CodedExams.save(exams, id, new ArrayList<>(List.of(
                response("I", "Wo Fo A P 1.0"), response("II", "D+ Mpo (2) A P 3.0 FABCOM1"),
                response("III", "D+ FC- Hd,Cg 3.0 PHR"), response("IV", "Wo F- Xy 5.5"),
                response("V", "Wo Fo A P 1.0 PSV"), response("VI", "Do Fu Bt"),
                response("VII", "W+ Mpo (H),Cg 1.0 GHR"), response("VIII", "Do FCo Bt"),
                response("IX", "Ddo Fu (2) Ad"), response("X", "Do Mpu (2) Hd GHR"))));
        ok("POST", "/api/exams/" + id + "/coding/confirm", null);
        return id;
    }

    long reportExam() throws Exception {
        long id = summaryExam();
        ok("POST", "/api/exams/" + id + "/summary/confirm", null);
        return id;
    }

    long completeExam(String text) throws Exception {
        long id = reportExam();
        ok("PUT", "/api/exams/" + id + "/report", Map.of("text", text));
        ok("POST", "/api/exams/" + id + "/report/confirm", null);
        return id;
    }

    // ---------- 저장된 것 ----------

    String fileName(long id) {
        return files.findById(id).orElseThrow().getFileName();
    }

    /** 디스크의 검사 파일을 그대로(암호문) */
    String raw(long id) throws IOException {
        return Files.readString(storage.pathOf(fileName(id)), StandardCharsets.UTF_8);
    }

    JsonNode fileJson(long id) throws IOException {
        return JSON.readTree(crypto.decrypt(raw(id)));
    }

    ExamState state(long id) {
        return ExamState.valueOf(jdbc.queryForObject("select state from exam where exam_id = ?", String.class, id));
    }

    int count(long id) {
        return jdbc.queryForObject("select count(*) from exam_report where exam_id = ?", Integer.class, id);
    }

    Map<String, Object> row(long id) {
        return jdbc.queryForMap("select * from exam_report where exam_id = ?", id);
    }

    // ---------- 실패 주입 ----------

    /** 검사 파일 쓰기가 실패한다(디스크 꽉 참 등) */
    void failFileWrites() {
        Mockito.doThrow(new java.io.UncheckedIOException(new IOException("시험용 쓰기 실패")))
                .when(storage).write(Mockito.anyString(), Mockito.any());
    }

    /** 검사 파일은 써졌는데 바로 뒤 DB 커밋이 실패한다 */
    void failCommitAfterFileWrite() {
        Mockito.doAnswer(inv -> {
            inv.callRealMethod();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    throw new IllegalStateException("시험용 커밋 실패");
                }
            });
            return null;
        }).when(storage).write(Mockito.anyString(), Mockito.any());
    }

    void healStorage() {
        Mockito.reset(storage);
    }
}
