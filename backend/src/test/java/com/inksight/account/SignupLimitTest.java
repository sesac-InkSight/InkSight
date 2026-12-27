package com.inksight.account;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 가입은 IP마다 시간당 횟수가 정해져 있다. 계정을 계속 만들어 계정별 AI 사용 한도를 피하지 못하게 한다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:signuplimit;MODE=MySQL", "inksight.signup-limit-per-ip=2"})
@AutoConfigureMockMvc
class SignupLimitTest {
    @Autowired MockMvc mvc;

    private ResultActions signup(String email, String ip) throws Exception {
        return mvc.perform(post("/api/account/signup").with(csrf()).with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"Passw0rdA\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
    }

    @Test
    void oneIpCannotKeepCreatingAccounts() throws Exception {
        signup("limit-a@example.com", "203.0.113.1").andExpect(status().isOk());
        signup("limit-b@example.com", "203.0.113.1").andExpect(status().isOk());
        signup("limit-c@example.com", "203.0.113.1").andExpect(status().isTooManyRequests());
        signup("limit-d@example.com", "203.0.113.2").andExpect(status().isOk()); // 다른 IP는 막히지 않는다
    }
}
