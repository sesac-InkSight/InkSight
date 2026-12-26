package com.inksight.admin;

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
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminpw;MODE=MySQL")
class AdminPasswordChangeTest {
    @Autowired MockMvc mvc;
    @Autowired AdminService admins;

    private MockHttpSession login(String id, String pw) throws Exception {
        MockHttpSession s = new MockHttpSession();
        mvc.perform(post("/api/auth/login").with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + id + "\",\"password\":\"" + pw + "\"}")).andExpect(status().isOk());
        return s;
    }

    private org.springframework.test.web.servlet.ResultActions change(MockHttpSession s, String cur, String next) throws Exception {
        return mvc.perform(post("/api/admin/users/password").with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + cur + "\",\"newPassword\":\"" + next + "\"}"));
    }

    private void assertAdmin(MockHttpSession s, boolean expected) throws Exception {
        mvc.perform(get("/api/auth/me").session(s)).andExpect(jsonPath("$.loggedIn").value(expected));
    }

    @Test
    void changesPasswordKeepsThisDeviceAndEndsOthers() throws Exception {
        admins.add("boss.one", "Passw0rdA");
        MockHttpSession here = login("boss.one", "Passw0rdA");
        MockHttpSession other = login("boss.one", "Passw0rdA");

        change(here, "wrongpass1", "NewPassw0rd1").andExpect(status().isBadRequest());
        change(here, "Passw0rdA", "short").andExpect(status().isBadRequest());
        change(here, "Passw0rdA", "11111111").andExpect(status().isBadRequest()); // 숫자만
        change(here, "Passw0rdA", "abcdefgh").andExpect(status().isBadRequest()); // 영문만
        change(here, "Passw0rdA", "Passw0rdA").andExpect(status().isBadRequest());
        String before = here.getId();
        change(here, "Passw0rdA", "NewPassw0rd1").andExpect(status().isOk());

        assertThat(here.getId()).isNotEqualTo(before); // 바꾸기 전 세션 번호는 버린다

        assertAdmin(here, true);
        assertAdmin(other, false);
        login("boss.one", "NewPassw0rd1"); // 새 비밀번호로 로그인할 수 있다
    }

    @Test
    void loggedOutCannotChange() throws Exception {
        change(new MockHttpSession(), "a", "bbbbbbbb1").andExpect(status().isUnauthorized());
    }
}
