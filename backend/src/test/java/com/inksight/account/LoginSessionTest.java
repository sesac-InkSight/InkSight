package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loginsessiontest;MODE=MySQL")
@AutoConfigureMockMvc
class LoginSessionTest {
    @Autowired
    private MockMvc mvc;

    @Test
    @DisplayName("가입과 로그인은 세션 번호를 새로 발급한다(세션 고정 방지)")
    void signupAndLoginChangeSessionId() throws Exception {
        String body = "{\"email\":\"" + UUID.randomUUID().toString().substring(0, 8)
                + "@hospital.com\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}";

        assertIdChanges("/api/account/signup", body);
        assertIdChanges("/api/account/login", body);
    }

    @Test
    @DisplayName("관리자 가입과 로그인도 세션 번호를 새로 발급한다")
    void adminSignupAndLoginChangeSessionId() throws Exception {
        String body = "{\"loginId\":\"session-admin\",\"password\":\"test1234\"}";

        assertIdChanges("/api/auth/signup", body);
        assertIdChanges("/api/auth/login", body);
    }

    /** 로그인 전에 이미 있던(남이 심어 둘 수 있는) 세션 번호로 요청한다 */
    private void assertIdChanges(String path, String body) throws Exception {
        MockHttpSession session = new MockHttpSession();
        String before = session.getId();

        var after = mvc.perform(post(path).with(csrf()).session(session)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);

        assertThat(after.getId()).as(path).isNotEqualTo(before);
    }
}
