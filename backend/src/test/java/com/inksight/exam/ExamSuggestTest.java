package com.inksight.exam;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:suggesttest;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 검사 기록 API는 로그인한 사람만 쓴다
class ExamSuggestTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    private org.springframework.mock.web.MockHttpSession here;

    @org.junit.jupiter.api.BeforeEach
    void signUp() throws Exception {
        // 추천어는 내 검사만 보여 주므로 가짜 로그인 대신 가입한 계정으로 시험한다
        String email = java.util.UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        here = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/account/signup")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .session(here).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        org.springframework.security.test.context.TestSecurityContextHolder.setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    void suggestsCodesAndNames() throws Exception {
        exams.create(new CreateExamRequest("ZQ-001", "홍길동", "2026-12-11"));
        exams.create(new CreateExamRequest("ZQ-002", "김길동", "2026-12-11"));
        mvc.perform(get("/api/exams/suggest").param("q", "zq-").session(here))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("code"));
        mvc.perform(get("/api/exams/suggest").param("q", "길동").session(here))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].kind").value("name"));
        mvc.perform(get("/api/exams/suggest").param("q", "   ").session(here))
                .andExpect(jsonPath("$.length()").value(0));
    }
}
