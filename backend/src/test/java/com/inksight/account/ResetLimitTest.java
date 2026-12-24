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

/** 비밀번호 찾기 메일은 같은 이메일에 1분에 한 번, 같은 IP에서 1시간에 10번까지만 받는다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:resetlimit;MODE=MySQL")
@AutoConfigureMockMvc
class ResetLimitTest {
    @Autowired MockMvc mvc;

    private ResultActions reset(String email, String ip) throws Exception {
        return mvc.perform(post("/api/account/password/reset").with(csrf()).with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}"));
    }

    @Test
    void oneIpCannotMailManyAccounts() throws Exception {
        for (int i = 0; i < 10; i++) {
            reset("many" + i + "@example.com", "203.0.113.1").andExpect(status().isOk());
        }
        reset("many10@example.com", "203.0.113.1").andExpect(status().isTooManyRequests());
        reset("many10@example.com", "203.0.113.2").andExpect(status().isOk()); // 다른 IP는 막히지 않는다
    }

    @Test
    void sameEmailWaitsEvenFromAnotherIp() throws Exception {
        reset("again@example.com", "203.0.113.3").andExpect(status().isOk());
        reset("AGAIN@example.com", "203.0.113.4").andExpect(status().isTooManyRequests());
    }
}
