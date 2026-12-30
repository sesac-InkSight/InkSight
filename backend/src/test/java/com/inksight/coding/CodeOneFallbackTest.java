package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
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

/** 반응 하나를 정리하다 예상치 못한 오류가 나도 그 반응만 "AI 제안 없음"이 되고 분석 전체는 끝난다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:codeonefallback;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
@Import(CodeOneFallbackTest.BrokenAiConfig.class)
class CodeOneFallbackTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    private MockHttpSession signUp(String email) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        return session;
    }

    /** 반응이 "고장"이면 결정인 목록이 빠진 답(정리 단계에서 오류가 나는 답)을 돌려주는 AI */
    @TestConfiguration
    static class BrokenAiConfig {
        @Bean
        @Primary
        CodingAi brokenAi() {
            return new CodingAi() {
                @Override
                public Suggestion suggest(Request req) {
                    List<String> dets = "고장".equals(req.response()) ? null : List.of("F");
                    return new Suggestion("o", dets, "o", false, List.of("A"), false, null, List.of(), false,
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
    void unexpectedErrorInOneResponseLeavesOnlyThatResponseWithoutSuggestion() throws Exception {
        MockHttpSession here = signUp("kim@hospital.com");
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("kim@hospital.com", null, "ROLE_USER"));

        long id = exams.create(new CreateExamRequest("CF-" + System.nanoTime(), null, "2026-12-21")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"},"
                        + "{\"card\":\"I\",\"response\":\"고장\"}]}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted());
        String state = "RUNNING";
        for (int i = 0; i < 300 && state.equals("RUNNING"); i++) {
            Thread.sleep(100);
            String body = mvc.perform(get("/api/exams/" + id + "/analysis/status").session(here)).andReturn().getResponse()
                    .getContentAsString();
            state = JsonMapper.builder().build().readTree(body).path("status").asString();
        }
        assertThat(state).isEqualTo("DONE");

        mvc.perform(get("/api/analysis").session(here).param("examId", String.valueOf(id)))
                .andExpect(jsonPath("$.state").value("ENCODING"))
                .andExpect(jsonPath("$.responses[0].coding.code").isNotEmpty())
                .andExpect(jsonPath("$.responses[1].coding.status").value(CodingService.NO_AI))
                .andExpect(jsonPath("$.responses[1].coding.code").isEmpty())
                .andExpect(jsonPath("$.responses[1].coding.ruleIssues[0]").value(CodingService.CODE_ONE_FAILED));
    }
}
