package com.inksight.report;

import com.inksight.coding.CodingService;
import com.inksight.exam.CodedExams;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.exam.ExamStorage;
import com.inksight.score.ExamSummary;
import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ExamSummaryRepository;
import com.inksight.score.ScoreService;
import com.sun.net.httpserver.HttpServer;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실제 Spring + H2(Flyway) + 암호화 검사 파일 + 실제 계산기(StructuralSummaryCalculator) + 실제 ServerReportAi.
 * AI 서버는 이 시험이 127.0.0.1 임의 포트에 띄운 로컬 모의 서버다(유료 API 호출 없음). 받은 요청 본문을 그대로 기록한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:reportsummarylink;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "inksight.ai.report-provider=server",
        "inksight.ai.provider=dummy",
        "inksight.ai.server-token=",
        "inksight.ai.timeout-seconds=5"
})
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
class ReportSummaryLinkIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> SECTIONS = List.of("location", "fq", "determinants", "contents", "approach",
            "specialScores", "core", "ideation", "affect", "mediation", "processing", "interpersonal",
            "selfPerception", "specialIndices");

    /** 로컬 모의 AI 서버 */
    static final HttpServer AI;
    static final List<String> BODIES = new CopyOnWriteArrayList<>();
    static final AtomicInteger NEXT_STATUS = new AtomicInteger(200);

    private MockHttpSession here;

    static {
        try {
            AI = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        AI.createContext("/internal/reports/draft", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            BODIES.add(body);
            int code = NEXT_STATUS.get();
            String reply;
            if (code == 200) {
                JsonNode summary = JSON.readTree(body).get("summary");
                JsonNode ebNode = summary.get("core").get("EB");
                String eb = ebNode.isObject() ? ebNode.get("left").asString() + ":" + ebNode.get("right").asString()
                        : ebNode.asString();
                reply = """
                        {"content":"모의 초안 EB=%s","model":"local-mock","promptVersion":"report-v6",
                         "evidenceScores":[{"section":"핵심","scores":[{"name":"EB","value":"%s"}]}]}"""
                        .formatted(eb, eb);
            } else {
                reply = "{\"error\":{\"code\":\"LLM_CALL_FAILED\"}}";
            }
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(code, out.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(out);
            }
        });
        AI.start();
    }

    @BeforeEach
    private void signUp() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 5) + "@hospital.com";
        here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());

        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @DynamicPropertySource
    static void aiUrl(DynamicPropertyRegistry r) {
        r.add("inksight.ai.server-url", () -> "http://127.0.0.1:" + AI.getAddress().getPort());
    }

    @AfterAll
    static void stopAi() {
        AI.stop(0);
    }

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @Autowired ExamStorage storage;
    @Autowired CodingService coding;
    @Autowired ScoreService scores;
    @Autowired ExamSummaryRepository summaries;
    @Autowired ReportAi reportAi;

    @BeforeEach
    void reset() {
        BODIES.clear();
        NEXT_STATUS.set(200);
    }

    // ───────────────────────── 준비 ─────────────────────────

    private static ExamDocument.Response response(int no, String card, String code) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setId("r" + no);
        r.setNo(no);
        r.setCard(card);
        r.setResponse("반응 " + no);
        r.setInquiry("질문 " + no);
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode(code);
        c.setCode(code);
        c.setConfirmed(true);
        r.setCoding(c);
        return r;
    }

    /** 부호 확정까지 마친 검사(SUMMARY). 요약표는 실제 계산기가 만들고 DB exam_summary에 저장된다 */
    private long summaryExam(String code) throws Exception {
        long id = exams.create(new CreateExamRequest(code, null, "2026-12-17")).getId();
        CodedExams.save(exams, id, new ArrayList<>(List.of(
                response(1, "I", "Wo Fo A P 1.0"),
                response(2, "II", "D+ Mpo (2) A P 3.0 FABCOM1"),
                response(3, "III", "D+ FC- Hd,Cg 3.0 PHR"),
                response(4, "IV", "Wo F- Xy 5.5"),
                response(5, "V", "Wo Fo A P 1.0 PSV"),
                response(6, "VI", "Do Fu Bt"),
                response(7, "VII", "W+ Mpo (H),Cg 1.0 GHR"),
                response(8, "VIII", "Do FCo Bt"),
                response(9, "IX", "Ddo Fu (2) Ad"),
                response(10, "X", "Do Mpu (2) Hd GHR"))));
        ExamDocument s = coding.confirmAll(id);
        assertThat(s.getState()).isEqualTo(ExamState.SUMMARY);
        assertThat(summaries.findByExamId(id)).as("부호 확정 때 DB 요약표가 만들어진다").isNotNull();
        return id;
    }

    /** 검사 파일과 DB에 note를 넣는다 */
    private void putNote(long id, String note) {
        ExamSummary summary = summaries.findByExamId(id);
        summary.setNote(note);
        summaries.saveAndFlush(summary);
        ExamDocument doc = exams.get(id);
        doc.getSummary().setNote(note);
        exams.save(doc);
    }

    private ExamSummaryDto dbSummary(long id) {
        return ExamSummaryDto.from(summaries.findByExamId(id));
    }

    /** 운영 API를 거치지 않고 DB 값을 직접 바꾼다(REPORT 이후 DB가 달라진 상황 흉내) */
    private void overwriteDb(long id, ExamSummaryDto dto) {
        ExamSummary row = summaries.findByExamId(id);
        ExamSummary n = dto.toEntity();
        row.update(n.getLocation(), n.getFq(), n.getDeterminants(), n.getContents(), n.getApproach(),
                n.getSpecialScores(), n.getCore(), n.getIdeation(), n.getAffect(), n.getMediation(),
                n.getProcessing(), n.getInterpersonal(), n.getSelfPerception(), n.getSpecialIndices(), n.getNote());
        summaries.saveAndFlush(row);
    }

    /** 계산기와 같은 모양으로 고친 값: EB는 {left, right} 정수와 실수의 쌍, XA%는 실수 */
    private static Map<String, Object> eb(String left, String right) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("left", Integer.parseInt(left));
        m.put("right", Double.parseDouble(right));
        return m;
    }

    private ExamSummaryDto overrides() {
        ExamSummaryDto o = new ExamSummaryDto();
        o.getCore().put("EB", eb("9", "1"));
        o.getMediation().put("XA%", 0.11);
        return o;
    }

    private String word(long id) throws Exception {
        byte[] bytes = mvc.perform(get("/api/exams/" + id + "/report.docx").session(here)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(bytes));
             XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            return x.getText();
        }
    }

    private int confirmSummary(long id) throws Exception {
        return mvc.perform(post("/api/exams/" + id + "/summary/confirm").with(csrf()).session(here)).andReturn().getResponse().getStatus();
    }

    private ExamDocument fileDoc(long id) {
        return storage.read(files.findById(id).orElseThrow().getFileName());
    }

    // ───────────────────────── 시험 ─────────────────────────

    @Test
    @DisplayName("실제 Bean 구성: ReportAi는 ServerReportAi(로컬 모의 서버)")
    void wiring() {
        assertThat(reportAi).isInstanceOf(ServerReportAi.class);
    }

    @Test
    @DisplayName("2·3·4·5·8. 수정 점수와 고치지 않은 지표가 모두 AI 서버로 가고, 성공 후 검사 파일에 최종 요약표·note·확정이 남는다")
    void editedSummaryFlowsToAiAndFile() throws Exception {
        long id = summaryExam("SL-001");
        putNote(id, "검사 파일 note");
        ExamSummaryDto calculated = dbSummary(id);
        Map<String, Object> calcSections = new LinkedHashMap<>(exams.get(id).getSummary().sections());
        // 계산 직후 검사 파일 값 == DB 값(값·자료형)
        for (String sec : SECTIONS) {
            ReportSummaryLinkTest.assertSameValuesAndTypes(calcSections.get(sec), calculated.sections().get(sec), sec);
        }

        scores.saveOverrides(id, overrides());
        ExamSummaryDto edited = dbSummary(id);
        assertThat(edited.getCore()).containsEntry("EB", eb("9", "1"));
        assertThat(exams.get(id).getSummary().getCore().get("EB"))
                .as("요약표 수정값이 검사 파일에도 반영된다")
                .isEqualTo(eb("9", "1"));

        assertThat(confirmSummary(id)).isEqualTo(200);

        assertThat(BODIES).hasSize(1);
        JsonNode body = JSON.readTree(BODIES.getFirst());
        JsonNode sent = body.get("summary");
        assertThat(body.get("examId").asLong()).isEqualTo(id);
        assertThat(sent.propertyNames()).containsExactlyElementsOf(SECTIONS);
        // 2. 수정 점수
        assertThat(sent.get("core").get("EB")).isEqualTo(JSON.valueToTree(eb("9", "1")));
        assertThat(sent.get("mediation").get("XA%").isDouble()).isTrue();
        assertThat(sent.get("mediation").get("XA%").asDouble()).isEqualTo(0.11);
        // 3·4. 고친 두 값을 빼면 계산기 출력과 JSON 값·자료형(int/double/string/bool/null/array/object)이 모두 같다
        Map<String, Object> expected = JSON.readValue(JSON.writeValueAsString(calcSections), Map.class);
        ((Map<String, Object>) expected.get("core")).put("EB", eb("9", "1"));
        ((Map<String, Object>) expected.get("mediation")).put("XA%", 0.11);
        assertThat(sent).isEqualTo(JSON.valueToTree(expected));
        assertThat(sent).isEqualTo(JSON.valueToTree(edited.sections()));

        // 5. 검사 파일(암호화 JSON)을 직접 읽어도 AI에 보낸 최종 요약표
        ExamDocument file = fileDoc(id);
        assertThat(files.findById(id).orElseThrow().getState()).isEqualTo(ExamState.REPORT);
        assertThat(file.getState()).isEqualTo(ExamState.REPORT);
        assertThat((JsonNode) JSON.valueToTree(file.getSummary().sections())).isEqualTo(sent);
        for (String sec : SECTIONS) {
            ReportSummaryLinkTest.assertSameValuesAndTypes(edited.sections().get(sec), file.getSummary().sections().get(sec), "file." + sec);
        }
        // 8. note 유지, confirmed=true
        assertThat(file.getSummary().getNote()).isEqualTo("검사 파일 note");
        assertThat(file.getSummary().isConfirmed()).isTrue();
        // 보고서는 DB(exam_report)에만 있다(#97)
        assertThat(file.getReport()).isNull();
        assertThat(exams.get(id).getReport().getText()).isEqualTo("모의 초안 EB=9:1.0");
        assertThat(exams.get(id).getReport().getBasis()).containsEntry("핵심 / EB", "9:1.0");
        // DB 요약표는 그대로
        assertThat((JsonNode) JSON.valueToTree(dbSummary(id).sections())).isEqualTo(sent);
    }

    @Test
    @DisplayName("6. AI 서버 실패(503)면 검사 파일·DB 상태·DB 요약표가 그대로이고, 다시 시도하면 성공한다")
    void aiFailureKeepsFileAndState() throws Exception {
        long id = summaryExam("SL-002");
        putNote(id, "실패 전 note");
        scores.saveOverrides(id, overrides());
        ExamDocument before = exams.get(id);
        JsonNode dbBefore = JSON.valueToTree(dbSummary(id).sections());

        NEXT_STATUS.set(503);
        assertThat(confirmSummary(id)).isEqualTo(503);

        assertThat(BODIES).hasSize(1);
        ExamDocument after = exams.get(id);
        assertThat(after).isEqualTo(before);
        assertThat(after.getState()).isEqualTo(ExamState.SUMMARY);
        assertThat(files.findById(id).orElseThrow().getState()).isEqualTo(ExamState.SUMMARY);
        assertThat(after.getReport()).isNull();
        assertThat(after.getSummary().isConfirmed()).isFalse();
        assertThat(after.getSummary().getNote()).isEqualTo("실패 전 note");
        assertThat(after.getSummary().getCore().get("EB"))
                .as("AI 생성 실패 후에도 수정된 요약표 점수가 유지된다")
                .isEqualTo(eb("9", "1"));
        assertThat((JsonNode) JSON.valueToTree(dbSummary(id).sections())).isEqualTo(dbBefore);

        NEXT_STATUS.set(200);
        assertThat(confirmSummary(id)).isEqualTo(200);
        assertThat(fileDoc(id).getSummary().getCore()).containsEntry("EB", eb("9", "1"));
    }

    @Test
    @DisplayName("7. DB 요약표가 없으면 404, AI 서버를 부르지 않고 검사 파일을 바꾸지 않는다")
    void missingDbSummaryNoAiCall() throws Exception {
        long id = summaryExam("SL-003");
        ExamDocument before = exams.get(id);
        summaries.delete(summaries.findByExamId(id));
        summaries.flush();

        assertThat(confirmSummary(id)).isEqualTo(404);

        assertThat(BODIES).isEmpty();
        assertThat(exams.get(id)).isEqualTo(before);
        assertThat(files.findById(id).orElseThrow().getState()).isEqualTo(ExamState.SUMMARY);
    }

    @Test
    @DisplayName("9. [정책 변경] SUMMARY + DB 요약표 없음: Word 200(검사 문서 요약표), 암호화 파일 바이트·DB·상태 불변, AI 호출 없음, 점수 확정은 여전히 404")
    void missingDbSummaryWordFallsBackToExamFile() throws Exception {
        long id = summaryExam("SL-005");
        putNote(id, "DB 없는 기존 검사 note");
        ExamDocument before = exams.get(id);
        Object fileEb = before.getSummary().getCore().get("EB");
        Object fileXa = before.getSummary().getMediation().get("XA%");
        summaries.delete(summaries.findByExamId(id));
        summaries.flush();
        com.inksight.exam.ExamFile rowBefore = files.findById(id).orElseThrow();
        java.time.LocalDateTime updatedBefore = rowBefore.getUpdatedAt();
        long versionBefore = rowBefore.getRecordVersion();
        java.nio.file.Path raw = storage.pathOf(rowBefore.getFileName());
        byte[] bytesBefore = java.nio.file.Files.readAllBytes(raw);
        java.nio.file.attribute.FileTime mtimeBefore = java.nio.file.Files.getLastModifiedTime(raw);
        long dbRowsBefore = summaries.count();

        var res = mvc.perform(get("/api/exams/" + id + "/report.docx").session(here)).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentType()).startsWith("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        String text;
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(res.getContentAsByteArray()));
             XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            text = x.getText();
        }
        String eb = fileEb instanceof Map<?, ?> m ? m.get("left") + ":" + m.get("right") : String.valueOf(fileEb);
        assertThat(text).containsPattern("EB\\s+" + java.util.regex.Pattern.quote(eb))
                .containsPattern("XA%\\s+" + java.util.regex.Pattern.quote(String.valueOf(fileXa)))
                .contains("DB 없는 기존 검사 note");

        // 내려받기는 아무것도 바꾸지 않는다
        assertThat(BODIES).as("AI 서버 호출 없음").isEmpty();
        assertThat(java.nio.file.Files.readAllBytes(raw)).as("암호화 검사 파일 바이트 불변").isEqualTo(bytesBefore);
        assertThat(java.nio.file.Files.getLastModifiedTime(raw)).isEqualTo(mtimeBefore);
        com.inksight.exam.ExamFile rowAfter = files.findById(id).orElseThrow();
        assertThat(rowAfter.getState()).isEqualTo(ExamState.SUMMARY);
        assertThat(rowAfter.getUpdatedAt()).isEqualTo(updatedBefore);
        assertThat(rowAfter.getRecordVersion()).isEqualTo(versionBefore);
        assertThat(summaries.findByExamId(id)).as("DB 요약표를 새로 만들지 않는다").isNull();
        assertThat(summaries.count()).isEqualTo(dbRowsBefore);
        assertThat(exams.get(id)).isEqualTo(before);

        // AI 보고서 생성은 기존대로 404
        assertThat(confirmSummary(id)).isEqualTo(404);
        assertThat(BODIES).isEmpty();
        assertThat(java.nio.file.Files.readAllBytes(raw)).isEqualTo(bytesBefore);
        assertThat(exams.get(id)).isEqualTo(before);
    }

    @Test
    @DisplayName("9·10·11. Word: SUMMARY는 DB 최신, REPORT·COMPLETE·재개 후에는 AI 생성 당시 점수. 저장·확정·재개 정상")
    void wordUsesRightSourceAndReportFlowWorks() throws Exception {
        long id = summaryExam("SL-004");
        Object calcEb = exams.get(id).getSummary().getCore().get("EB");
        assertThat(calcEb).isNotEqualTo(eb("9", "1"));

        // 9. SUMMARY: DB 최신
        scores.saveOverrides(id, overrides());
        ExamDocument beforeWord = fileDoc(id);
        assertThat(beforeWord.getSummary().getCore().get("EB"))
                .as("Word 다운로드 전 검사 파일에도 수정값이 반영되어 있다")
                .isEqualTo(eb("9", "1"));
        String w1 = word(id);
        assertThat(w1).containsPattern("EB\\s+9:1").containsPattern("XA%\\s+0\\.11");
        assertThat(fileDoc(id))
                .as("Word 다운로드 전후 검사 파일 내용이 유지된다")
                .isEqualTo(beforeWord);

        assertThat(confirmSummary(id)).isEqualTo(200);

        // 생성 뒤 DB가 달라짐
        ExamSummaryDto later = dbSummary(id);
        later.getCore().put("EB", eb("5", "5"));
        later.getMediation().put("XA%", 0.55);
        overwriteDb(id, later);

        // 10. REPORT
        String w2 = word(id);
        assertThat(w2).containsPattern("EB\\s+9:1").containsPattern("XA%\\s+0\\.11").doesNotContain("5:5").doesNotContainPattern("XA%\\s+0\\.55");

        // 11. 저장 → 확정 → (10. COMPLETE) → 재개 → 저장
        mvc.perform(put("/api/exams/" + id + "/report").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"수정한 보고서\"}")).andExpect(status().isOk());
        assertThat(exams.get(id).getReport().getText()).isEqualTo("수정한 보고서");
        mvc.perform(post("/api/exams/" + id + "/report/confirm").with(csrf()).session(here)).andExpect(status().isOk());
        assertThat(files.findById(id).orElseThrow().getState()).isEqualTo(ExamState.COMPLETE);
        assertThat(exams.get(id).getReport().isConfirmed()).isTrue();
        String w3 = word(id);
        assertThat(w3).containsPattern("EB\\s+9:1").contains("수정한 보고서").doesNotContain("5:5");
        mvc.perform(post("/api/exams/" + id + "/report/reopen").with(csrf()).session(here)).andExpect(status().isOk());
        assertThat(files.findById(id).orElseThrow().getState()).isEqualTo(ExamState.REPORT);
        assertThat(word(id)).containsPattern("EB\\s+9:1").doesNotContain("5:5");
        mvc.perform(put("/api/exams/" + id + "/report").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"다시 고친 보고서\"}")).andExpect(status().isOk());
        ExamDocument f = fileDoc(id);
        assertThat(f.getReport()).isNull();
        ExamDocument.Report saved = exams.get(id).getReport();
        assertThat(saved.getText()).isEqualTo("다시 고친 보고서");
        assertThat(saved.getAiDraft()).isEqualTo("모의 초안 EB=9:1.0");
        assertThat(f.getSummary().getCore()).containsEntry("EB", eb("9", "1"));
        assertThat(f.getSummary().isConfirmed()).isTrue();
        assertThat(BODIES).as("저장·확정·재개·내려받기는 AI를 부르지 않는다").hasSize(1);

        // 요약표로 돌아가면 다시 DB 최신(5:5)으로 내려받고, 재생성은 DB 최신을 보낸다
        mvc.perform(post("/api/exams/" + id + "/summary/reopen").with(csrf()).session(here)).andExpect(status().isOk());
        assertThat(word(id)).containsPattern("EB\\s+5:5").doesNotContain("9:1");
        assertThat(confirmSummary(id)).isEqualTo(200);
        assertThat(JSON.readTree(BODIES.get(1)).get("summary").get("core").get("EB")).isEqualTo(JSON.valueToTree(eb("5", "5")));
        assertThat(exams.get(id).getReport().getText()).isEqualTo("모의 초안 EB=5:5.0");
    }
}
