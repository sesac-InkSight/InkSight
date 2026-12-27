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

/** 다시 분석할 때 AI가 실패해도, 확정해 둔 부호를 빈 결과로 덮어쓰지 않는다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:analysisaifailure;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
@Import(AnalysisAiFailureTest.SwitchableAiConfig.class)
class AnalysisAiFailureTest {
    static volatile boolean aiDown;
    static volatile String failing; // 이 반응만 제안에 실패한다

    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    @TestConfiguration
    static class SwitchableAiConfig {
        @Bean
        @Primary
        CodingAi switchableAi() {
            return new CodingAi() {
                @Override
                public Suggestion suggest(Request req) {
                    if (aiDown || req.response().equals(failing)) {
                        throw new NoSuggestionException("AI 서버 502");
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
    void reanalysisThatFailsForEveryResponseKeepsExistingCodes() throws Exception {
        aiDown = false;
        MockHttpSession here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"allfailed@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("allfailed@hospital.com", null, "ROLE_USER"));
        long id = exams.create(new CreateExamRequest("AF-" + System.nanoTime(), null, "2026-12-25")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());
        assertThat(analyze(here, id, false)).contains("DONE");
        ExamDocument.Response first = exams.get(id).getResponses().getFirst();
        String code = first.getCoding().getCode();

        aiDown = true;
        String body = analyze(here, id, true);

        assertThat(body).contains("FAILED").contains(CodingService.AI_DOWN);
        ExamDocument after = exams.get(id);
        assertThat(after.getState()).isEqualTo(ExamState.ENCODING);
        assertThat(after.getResponses().getFirst().getCoding().getCode()).isEqualTo(code);
    }

    @Test
    void reanalysisThatFailsForOneResponseKeepsThatConfirmedCode() throws Exception {
        aiDown = false;
        failing = null;
        MockHttpSession here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"onefailed@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("onefailed@hospital.com", null, "ROLE_USER"));
        long id = exams.create(new CreateExamRequest("OF-" + System.nanoTime(), null, "2026-12-25")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"},"
                        + "{\"card\":\"I\",\"response\":\"새\"}]}"))
                .andExpect(status().isOk());
        assertThat(analyze(here, id, false)).contains("DONE");
        ExamDocument doc = exams.get(id);
        ExamDocument.Coding confirmed = doc.getResponses().get(1).getCoding();
        confirmed.setConfirmed(true);
        confirmed.setStatus(CodingService.DONE);
        exams.save(doc);

        failing = "새";
        assertThat(analyze(here, id, true)).contains("DONE");

        ExamDocument.Coding kept = exams.get(id).getResponses().get(1).getCoding();
        assertThat(kept.getCode()).isEqualTo(confirmed.getCode());
        assertThat(kept.isConfirmed()).isTrue();
        assertThat(kept.getRuleIssues().stream().filter(i -> i.contains("PSV"))).hasSize(1);
        assertThat(kept.getRuleIssues()).containsOnlyOnce(CodingService.KEPT_OLD_CODE);
        assertThat(kept.getStatus()).isEqualTo(CodingService.DONE);

        // 확정하지 않은 옛 부호는 "확인 필요"가 되고, 또 실패해도 안내는 한 번만 붙는다
        ExamDocument again = exams.get(id);
        again.getResponses().get(1).getCoding().setConfirmed(false);
        exams.save(again);
        assertThat(analyze(here, id, true)).contains("DONE");

        ExamDocument.Coding open = exams.get(id).getResponses().get(1).getCoding();
        assertThat(open.getStatus()).isEqualTo(CodingService.CHECK);
        assertThat(open.getRuleIssues()).containsOnlyOnce(CodingService.KEPT_OLD_CODE);
    }

    private String analyze(MockHttpSession session, long id, boolean force) throws Exception {
        mvc.perform(post("/api/exams/" + id + "/analysis").param("force", String.valueOf(force)).with(csrf())
                .session(session)).andExpect(status().isAccepted());
        String body = "";
        String state = "RUNNING";
        for (int i = 0; i < 300 && state.equals("RUNNING"); i++) {
            Thread.sleep(100);
            body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(session)).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            state = JsonMapper.builder().build().readTree(body).path("status").asString();
        }
        return body;
    }
}
