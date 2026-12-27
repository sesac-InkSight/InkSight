package com.inksight.exam;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.testSecurityContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 검색어 추천에는 내 검사의 내담자 코드와 이름만 나온다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:suggestown;MODE=MySQL")
class SuggestOwnershipTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService service;

    private MockHttpSession signUp() throws Exception {
        TestSecurityContextHolder.clearContext();
        String email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
        return session;
    }

    @Test
    void suggestionsNeverShowAnotherAccountsCodesOrNames() throws Exception {
        signUp();
        service.create(new CreateExamRequest("ZZ-SECRET", "비밀이름", "2026-12-10"));

        MockHttpSession other = signUp();
        service.create(new CreateExamRequest("ZZ-MINE", null, "2026-12-10"));

        mvc.perform(get("/api/exams/suggest").param("q", "ZZ").with(testSecurityContext()).session(other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].text").value("ZZ-MINE"));
        mvc.perform(get("/api/exams/suggest").param("q", "비밀").with(testSecurityContext()).session(other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
}
