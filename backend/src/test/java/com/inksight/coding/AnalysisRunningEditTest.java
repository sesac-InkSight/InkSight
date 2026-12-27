package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

/**
 * 다시 분석이 도는 동안에는 부호를 바꿀 수 없다. 분석이 끝나면서 덮어써 확정한 부호가 사라지기 때문이다.
 * AI 대역이 분석 도중에 멈춰 서서, 그 사이에 (새로 고친 화면처럼) 부호를 바꾸려는 상황을 만든다.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:analysisrunningedit;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER")
@Import(AnalysisRunningEditTest.SlowAiConfig.class)
class AnalysisRunningEditTest {
    static volatile CountDownLatch STARTED = new CountDownLatch(0);
    static volatile CountDownLatch RELEASE = new CountDownLatch(0);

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
                .content("{\"email\":\"running@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken("running@hospital.com", null, "ROLE_USER"));
        long id = exams.create(new CreateExamRequest("RC-" + System.nanoTime(), null, "2026-12-24")).getId();
        mvc.perform(post("/api/record/submit").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
                .andExpect(status().isOk());

        String base = "/api/exams/" + id;
        mvc.perform(post(base + "/analysis").with(csrf()).session(here)).andExpect(status().isAccepted());
        waitDone(here, base);
        String path = base + "/responses/" + exams.get(id).getResponses().getFirst().getId();

        STARTED = new CountDownLatch(1);
        RELEASE = new CountDownLatch(1);
        mvc.perform(post(base + "/analysis?force=true").with(csrf()).session(here)).andExpect(status().isAccepted());
        assertThat(STARTED.await(10, TimeUnit.SECONDS)).isTrue();
        try {
            for (var request : List.of(
                    put(path + "/code").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"Wo Fo A\"}"),
                    post(path + "/accept"),
                    post(path + "/unconfirm"),
                    post(base + "/coding/confirm"),
                    post(base + "/coding/reopen"))) {
                var response = mvc.perform(request.with(csrf()).session(here)).andReturn().getResponse();
                response.setCharacterEncoding("UTF-8");
                assertThat(response.getStatus()).isEqualTo(409);
                assertThat(response.getContentAsString()).contains("다시 분석하는 중");
            }
        } finally {
            RELEASE.countDown();
        }

        // 분석이 끝나면 다시 고칠 수 있다
        waitDone(here, base);
        mvc.perform(post(path + "/unconfirm").with(csrf()).session(here)).andExpect(status().isOk());
    }

    private void waitDone(MockHttpSession here, String base) throws Exception {
        for (int i = 0; i < 300; i++) {
            String body = mvc.perform(get(base + "/analysis/status").session(here)).andReturn().getResponse()
                    .getContentAsString();
            if (!body.contains("RUNNING")) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("분석이 끝나지 않았습니다.");
    }
}
