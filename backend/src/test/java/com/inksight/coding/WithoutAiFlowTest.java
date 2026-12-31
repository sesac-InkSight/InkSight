package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.report.ReportAi;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

/** AI 비용을 다 써서 AI가 모두 실패해도 부호 입력, 구조적 요약, 보고서, 내려받기까지 할 수 있고 같은 DB에 저장된다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:withoutai;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
@Import(WithoutAiFlowTest.NoMoneyConfig.class)
class WithoutAiFlowTest {
    static final AtomicInteger CALLS = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired JdbcTemplate jdbc;
    private final MockHttpSession here = new MockHttpSession();
    private long id;

    @TestConfiguration
    static class NoMoneyConfig {
        @Bean
        @Primary
        CodingAi noMoneyCoding() {
            return new CodingAi() {
                @Override
                public Suggestion suggest(Request req) {
                    CALLS.incrementAndGet();
                    throw new AiQuotaExceededException("한도 초과", null, null);
                }

                @Override
                public String modelName() {
                    return "test-ai";
                }

                @Override
                public String promptVersion() {
                    return "1";
                }
            };
        }

        @Bean
        @Primary
        ReportAi noMoneyReport() {
            return new ReportAi() {
                @Override
                public Draft draft(long examId, Map<String, Object> summary) {
                    CALLS.incrementAndGet();
                    throw new IllegalStateException("한도 초과");
                }

                @Override
                public String modelName() {
                    return "test-ai";
                }
            };
        }
    }

    @BeforeEach
    void examReady() throws Exception {
        String email = "m" + System.nanoTime() + "@hospital.com";
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}"))
                .andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
        id = exams.create(new CreateExamRequest("NA-" + System.nanoTime(), null, "2026-12-31")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"박쥐\",\"wholeW\":true},"
                        + "{\"card\":\"V\",\"response\":\"나비\",\"wholeW\":true}]}")).andExpect(status().isOk());
        CALLS.set(0);
    }

    @Test
    void finishesTheExamWithoutCallingAi() throws Exception {
        send("/analysis/manual", 200);
        ExamDocument doc = exams.get(id);
        assertThat(doc.getState()).isEqualTo(ExamState.ENCODING);
        assertThat(doc.getResponses()).allSatisfy(r -> {
            assertThat(r.getCoding().getLocation()).isEqualTo("W");
            assertThat(r.getCoding().getStatus()).isEqualTo(CodingService.AI_SKIPPED);
            assertThat(r.getCoding().getRuleIssues()).contains(CodingService.MANUAL_ISSUE);
        });

        for (ExamDocument.Response r : doc.getResponses()) {
            mvc.perform(put("/api/exams/" + id + "/responses/" + r.getId() + "/code").with(csrf()).session(here)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"Wo Fo A P 1.0\"}")).andExpect(status().isOk());
        }
        send("/coding/confirm", 200);
        send("/summary/confirm", 503); // AI 초안은 실패한다
        assertThat(exams.get(id).getState()).isEqualTo(ExamState.SUMMARY);
        int beforeManual = CALLS.get();
        send("/summary/confirm?ai=false", 200);
        assertThat(CALLS.get()).isEqualTo(beforeManual).isEqualTo(1);
        send("/report/confirm", 400); // 빈 보고서는 확정하지 못한다
        mvc.perform(put("/api/exams/" + id + "/report").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"직접 쓴 보고서\",\"baseText\":\"\"}")).andExpect(status().isOk());
        send("/report/confirm", 200);

        // 다시 읽은 값과 DB 표: AI를 쓸 때와 같은 자리에 있다
        ExamDocument done = exams.get(id);
        assertThat(done.getState()).isEqualTo(ExamState.COMPLETE);
        assertThat(done.getResponses()).allSatisfy(r -> assertThat(r.getCoding().getCode()).isEqualTo("Wo Fo A P 1.0"));
        assertThat(done.getSummary().isConfirmed()).isTrue();
        assertThat(done.getReport().getText()).isEqualTo("직접 쓴 보고서");
        assertThat(done.getReport().getAiDraft()).isNull();
        assertThat(count("exam_summary")).isEqualTo(1);
        assertThat(count("exam_report")).isEqualTo(1);
        // 한글(.hwpx) 파일은 AI 서버 프로그램이 만들어 여기서는 Word만 확인한다
        mvc.perform(get("/api/exams/" + id + "/report.docx").session(here)).andExpect(status().isOk());
    }

    @Test
    void manualStartWorksAfterAiFailsButNotTwice() throws Exception {
        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted());
        String body = "RUNNING";
        for (int i = 0; i < 100 && body.contains("RUNNING"); i++) {
            Thread.sleep(50);
            body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here)).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(body).contains("FAILED").contains(CodingService.AI_QUOTA);
        send("/analysis/manual", 200);
        send("/analysis/manual", 409); // 입력한 부호를 지우지 않는다
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table + " where exam_id = ?", Integer.class, id);
    }

    private void send(String path, int expected) throws Exception {
        mvc.perform(post("/api/exams/" + id + path).with(csrf()).session(here)).andExpect(status().is(expected));
    }
}
