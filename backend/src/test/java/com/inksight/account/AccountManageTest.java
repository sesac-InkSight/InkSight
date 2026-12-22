package com.inksight.account;


import com.inksight.admin.AdminUser;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:accounttest;MODE=MySQL")
class AccountManageTest {
    @Autowired AccountService accounts;

    @Autowired MockMvc mvc;

    private MockHttpSession login(String email, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/login").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andExpect(status().isOk());
        return session;
    }

    private void assertLoggedIn(MockHttpSession session, boolean expected) throws Exception {
        mvc.perform(get("/api/account/me").session(session)).andExpect(jsonPath("$.loggedIn").value(expected));
    }

    @Test
    void changingPasswordEndsOtherDevicesButKeepsThisOne() throws Exception {
        accounts.signup("change-a@example.com", "Passw0rdA", null);
        MockHttpSession here = login("change-a@example.com", "Passw0rdA");
        MockHttpSession other = login("change-a@example.com", "Passw0rdA");

        mvc.perform(post("/api/account/password").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"Passw0rdA\",\"newPassword\":\"NewPassw0rd1\"}")).andExpect(status().isOk());

        assertLoggedIn(here, true);
        assertLoggedIn(other, false);
        assertLoggedIn(login("change-a@example.com", "NewPassw0rd1"), true);
    }

    @Test
    void workCanBeChangedOrClearedAndOnlyWhenLoggedIn() throws Exception {
        accounts.signup("work-a@example.com", "Passw0rdA", "가병원");
        MockHttpSession here = login("work-a@example.com", "Passw0rdA");
        MockHttpSession other = login("work-a@example.com", "Passw0rdA");

        mvc.perform(put("/api/account/work").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"work\":\"  나병원 정신건강의학과 \"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.work").value("나병원 정신건강의학과"));
        mvc.perform(get("/api/account/me").session(here)).andExpect(jsonPath("$.work").value("나병원 정신건강의학과"));
        assertLoggedIn(other, true); // 소속 변경은 다른 기기의 로그인을 끊지 않는다

        mvc.perform(put("/api/account/work").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"work\":\"\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.work").doesNotExist());
        mvc.perform(put("/api/account/work").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"work\":\"" + "가".repeat(101) + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/account/work").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"work\":\"다병원\"}")).andExpect(status().isUnauthorized());
    }
}
