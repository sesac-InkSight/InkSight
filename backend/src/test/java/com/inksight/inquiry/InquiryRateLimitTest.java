package com.inksight.inquiry;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 문의 작성은 IP당 시간당 30번까지만 받는다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:inquiryratelimit;MODE=MySQL")
@AutoConfigureMockMvc
class InquiryRateLimitTest {
    @Autowired MockMvc mvc;

    private org.springframework.test.web.servlet.ResultActions send(String ip) throws Exception {
        return mvc.perform(post("/api/inquiries").with(csrf()).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content("{\"text\":\"문의\"}"));
    }

    @Test
    void thirtyOneFromOneIpIsRefusedButAnotherIpIsFine() throws Exception {
        for (int i = 0; i < 30; i++) {
            send("203.0.113.9").andExpect(status().isCreated());
        }
        send("203.0.113.9").andExpect(status().isTooManyRequests());
        send("203.0.113.10").andExpect(status().isCreated());
    }

    @Test
    @org.springframework.security.test.context.support.WithMockUser(username = "writer@hospital.com", roles = "USER")
    void loggedInAccountIsLimitedToTenEvenFromManyIps() throws Exception {
        for (int i = 0; i < 10; i++) {
            send("198.51.100." + i).andExpect(status().isCreated());
        }
        send("198.51.100.99").andExpect(status().isTooManyRequests());
    }
}
