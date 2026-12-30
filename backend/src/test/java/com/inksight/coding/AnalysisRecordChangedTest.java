package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 분석이 도는 동안 검사 기록을 고치면, 분석이 끝나도 옛 반응으로 덮어쓰지 않고 결과를 버린다.
 * AI 대역이 분석 도중에 멈춰 서서, 그 사이에 기록을 고치는 상황을 만든다.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:analysisrecordchanged;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
@Import(AnalysisRecordChangedTest.SlowAiConfig.class)
class AnalysisRecordChangedTest {
    /** 시험마다 새로 만든다. AI 대역은 STARTED를 알리고 RELEASE를 기다린다 */
    static volatile CountDownLatch STARTED;
    static volatile CountDownLatch RELEASE;

    @BeforeEach
    void freshLatches() {
        STARTED = new CountDownLatch(1);
        RELEASE = new CountDownLatch(1);
    }

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    @TestConfiguration
    static class SlowAiConfig {
        @Bean
        @Primary
        CodingAi slowAi() {
            return new CodingAi() {
                @Override
                public Suggestion suggest(Request req) {
                    STARTED.countDown();
                    try {
                        RELEASE.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return new Suggestion("o", List.of("F"), "o", false, List.of("A"), false, null, List.of(), false,
                            "근거", 0.8, req.response(), req.inquiry(), "test-ai", "1", null);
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
    }

    @Test
    void recordEditedDuringAnalysisIsNotOverwritten() throws Exception {
        MockHttpSession here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"changed@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("changed@hospital.com", null, "ROLE_USER"));
        long id = exams.create(new CreateExamRequest("RC-" + System.nanoTime(), null, "2026-12-24")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted());
        assertThat(STARTED.await(10, TimeUnit.SECONDS)).isTrue();

        // 분석이 AI를 기다리는 동안 다른 탭에서 반응을 고친다
        ExamDocument now = exams.get(id);
        ExamDocument.Response edited = now.getResponses().getFirst();
        edited.setResponse("고친 반응");
        exams.saveResponses(id, List.of(edited));
        RELEASE.countDown();

        String state = "RUNNING";
        String body = "";
        for (int i = 0; i < 300 && state.equals("RUNNING"); i++) {
            Thread.sleep(100);
            body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here)).andReturn().getResponse()
                    .getContentAsString();
            state = JsonMapper.builder().build().readTree(body).path("status").asString();
        }
        assertThat(state).isEqualTo("FAILED");
        assertThat(body).contains("검사 기록이 바뀌어");

        ExamDocument after = exams.get(id);
        assertThat(after.getState()).isEqualTo(ExamState.EXAMINATION);
        assertThat(after.getResponses().getFirst().getResponse()).isEqualTo("고친 반응");
        assertThat(after.getResponses().getFirst().getCoding()).isNull();
    }

    @Test
    void recordReopenedDuringReanalysisStaysOpen() throws Exception {
        MockHttpSession here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"reopened@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("reopened@hospital.com", null, "ROLE_USER"));
        long id = exams.create(new CreateExamRequest("RO-" + System.nanoTime(), null, "2026-12-24")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());

        RELEASE.countDown(); // 첫 분석은 바로 끝낸다
        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted());
        assertThat(finishedStatus(id, here)).contains("\"DONE\"");

        freshLatches();
        mvc.perform(post("/api/exams/" + id + "/analysis").param("force", "true").with(csrf()).session(here))
                .andExpect(status().isAccepted());
        assertThat(STARTED.await(10, TimeUnit.SECONDS)).isTrue();

        // 다시 분석하는 동안 다른 탭에서 [검사 기록 고치기]
        ExamDocument reopened = exams.reopenRecord(id);
        assertThat(reopened.getRecordVersion()).isEqualTo(exams.get(id).getRecordVersion()); // 화면이 이 번호로 저장한다
        RELEASE.countDown();

        assertThat(finishedStatus(id, here)).contains("검사 기록이 바뀌어");
        ExamDocument after = exams.get(id);
        assertThat(after.getState()).isEqualTo(ExamState.EXAMINATION);
        assertThat(after.getResponses().getFirst().getCoding()).isNull();
    }

    private String finishedStatus(long id, MockHttpSession here) throws Exception {
        String body = "";
        for (int i = 0; i < 300; i++) {
            body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here)).andReturn().getResponse()
                    .getContentAsString();
            if (!body.contains("\"RUNNING\"")) {
                break;
            }
            Thread.sleep(100);
        }
        return body;
    }
}
