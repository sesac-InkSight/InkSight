package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:accountpwsession;MODE=MySQL")
class AccountPasswordSessionTest {
    @Autowired MockMvc mvc;

    @Test
    void changingThePasswordReplacesTheSessionIdAndKeepsThisDeviceLoggedIn() throws Exception {
        MockHttpSession s = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"session@example.com\",\"password\":\"Passw0rdA\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        String before = s.getId();

        mvc.perform(post("/api/account/password").with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"Passw0rdA\",\"newPassword\":\"NewPassw0rd1\"}")).andExpect(status().isOk());

        assertThat(s.getId()).isNotEqualTo(before); // 바꾸기 전 세션 번호는 버린다
        mvc.perform(get("/api/account/me").session(s)).andExpect(jsonPath("$.loggedIn").value(true));
    }
}
