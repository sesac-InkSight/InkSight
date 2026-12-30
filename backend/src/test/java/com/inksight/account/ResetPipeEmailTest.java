package com.inksight.account;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:resetpipetest;MODE=MySQL")
@AutoConfigureMockMvc
class ResetPipeEmailTest {
    @Autowired
    private MockMvc mvc;
    @Autowired
    private AccountService accounts;
    @Autowired
    private ResetToken tokens;

    @Test
    @DisplayName("이메일에 |가 있어도 재설정 링크로 비밀번호를 바꿀 수 있다")
    void resetsPasswordOfEmailContainingPipe() throws Exception {
        String email = "a|" + UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        send("/api/account/signup", "{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}").andExpect(status().isOk());

        String token = tokens.issue(accounts.find(email));
        send("/api/account/password/reset/confirm", "{\"token\":\"" + token + "\",\"newPassword\":\"next5678\"}")
                .andExpect(status().isOk());

        send("/api/account/login", "{\"email\":\"" + email + "\",\"password\":\"next5678\",\"agreeTerms\":true,\"agreePrivacy\":true}").andExpect(status().isOk());
    }

    private ResultActions send(String path, String body) throws Exception {
        return mvc.perform(post(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
