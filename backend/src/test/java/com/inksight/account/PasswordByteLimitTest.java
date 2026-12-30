package com.inksight.account;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** bcrypt는 72바이트까지만 받는다. 한글은 한 글자가 3바이트라 글자 수 규칙만으로는 넘을 수 있다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:pwbytes;MODE=MySQL")
@AutoConfigureMockMvc
class PasswordByteLimitTest {
    @Autowired MockMvc mvc;

    private ResultActions signup(String email, String password) throws Exception {
        return mvc.perform(post("/api/account/signup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
    }

    @Test
    void passwordOver72BytesIsRefusedWithAReason() throws Exception {
        signup("bytes-a@example.com", "a1" + "가".repeat(30)) // 32글자, 92바이트
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("너무 깁니다")));
    }

    @Test
    void exactly72BytesIsAccepted() throws Exception {
        signup("bytes-b@example.com", "a1x" + "가".repeat(23)).andExpect(status().isOk()); // 3 + 69 = 72바이트
    }
}
