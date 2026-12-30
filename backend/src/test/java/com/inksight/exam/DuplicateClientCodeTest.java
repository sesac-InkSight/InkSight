package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.common.ApiException;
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

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:dupcode;MODE=MySQL")
class DuplicateClientCodeTest {
    @Autowired ExamService service;
    @Autowired MockMvc mvc;

    private MockHttpSession lastSession; // 가입하면 바로 로그인된 세션

    private void signUpAndLogIn() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        lastSession = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(lastSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    void sameCodeInTheSameAccountIsRefusedEvenWithOtherCaseOrSpaces() throws Exception {
        signUpAndLogIn();
        service.create(new CreateExamRequest("C-0010", null, "2026-12-10"));

        for (String again : new String[] {"C-0010", "c-0010", "  C-0010 "}) {
            assertThatThrownBy(() -> service.create(new CreateExamRequest(again, null, "2026-12-11")))
                    .isInstanceOfSatisfying(ApiException.class, e -> {
                        assertThat(e.getCode()).isEqualTo(ExamService.DUPLICATE_CLIENT_CODE);
                        assertThat(e.getStatus().value()).isEqualTo(409);
                    });
        }
        service.create(new CreateExamRequest("C-0011", null, "2026-12-11")); // 다른 코드는 만들 수 있다
    }

    @Test
    void anotherAccountMayUseTheSameCode() throws Exception {
        signUpAndLogIn();
        service.create(new CreateExamRequest("C-7777", null, "2026-12-10"));

        signUpAndLogIn(); // 다른 임상심리사
        assertThat(service.create(new CreateExamRequest("C-7777", null, "2026-12-10")).getId()).isNotNull();
    }

    @Test
    void apiAnswers409WithCode() throws Exception {
        signUpAndLogIn();
        service.create(new CreateExamRequest("C-8888", null, "2026-12-10"));

        mvc.perform(post("/api/exams").with(csrf()).session(lastSession).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientCode\":\"C-8888\",\"examDate\":\"2026-12-12\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_CLIENT_CODE"));
    }
}
