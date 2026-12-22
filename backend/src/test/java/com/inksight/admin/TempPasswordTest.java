package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.account.AccountService;
import com.inksight.account.PasswordMailer;
import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:temppw;MODE=MySQL")
class TempPasswordTest {
    @Autowired MockMvc mvc;
    @Autowired AdminService admins;
    @Autowired AccountService accounts;
    @MockitoBean PasswordMailer mailer;

    private MockHttpSession login(String url, String body) throws Exception {
        MockHttpSession s = new MockHttpSession();
        mvc.perform(post(url).with(csrf()).session(s).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        return s;
    }

    private MockHttpSession clinician(String email, String pw) throws Exception {
        return login("/api/account/login", "{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"}");
    }

    @Test
    void adminIssuesTempPasswordThatMustBeChanged() throws Exception {
        long id = accounts.signup("tmp-a@example.com", "Passw0rdA", "가병원").getId();
        admins.add("tmp.boss", "Passw0rdA");
        MockHttpSession boss = login("/api/auth/login", "{\"loginId\":\"tmp.boss\",\"password\":\"Passw0rdA\"}");
        MockHttpSession open = clinician("tmp-a@example.com", "Passw0rdA");

        String body = mvc.perform(post("/api/admin/users/clinicians/" + id + "/temp-password").with(csrf()).session(boss))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.email").value("tmp-a@example.com")).andExpect(jsonPath("$.password").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("assword"); // 관리자에게는 비밀번호를 보여 주지 않는다
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendTempPassword(eq("tmp-a@example.com"), sent.capture());
        String temp = sent.getValue();

        assertThat(temp).matches("^(?=.*[A-Za-z])(?=.*\\d).{12}$"); // 비밀번호 규칙을 지킨다
        mvc.perform(get("/api/account/me").session(open)).andExpect(jsonPath("$.loggedIn").value(false)); // 열려 있던 로그인은 끊긴다
        mvc.perform(post("/api/account/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"tmp-a@example.com\",\"password\":\"Passw0rdA\"}")).andExpect(status().isUnauthorized());
        MockHttpSession fresh = clinician("tmp-a@example.com", temp);
        mvc.perform(get("/api/account/me").session(fresh)).andExpect(jsonPath("$.tempPassword").value(true));

        mvc.perform(post("/api/account/password").with(csrf()).session(fresh).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + temp + "\",\"newPassword\":\"NewPassw0rd1\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/account/me").session(fresh)).andExpect(jsonPath("$.tempPassword").value(false));
    }

    @Test
    void failedMailChangesNothing() throws Exception {
        long id = accounts.signup("tmp-d@example.com", "Passw0rdA", null).getId();
        admins.add("tmp.boss4", "Passw0rdA");
        MockHttpSession boss = login("/api/auth/login", "{\"loginId\":\"tmp.boss4\",\"password\":\"Passw0rdA\"}");
        MockHttpSession open = clinician("tmp-d@example.com", "Passw0rdA");
        doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일을 보내지 못했습니다.")).when(mailer).sendTempPassword(any(), any());

        mvc.perform(post("/api/admin/users/clinicians/" + id + "/temp-password").with(csrf()).session(boss))
                .andExpect(status().isServiceUnavailable());

        mvc.perform(get("/api/account/me").session(open)).andExpect(jsonPath("$.loggedIn").value(true)); // 로그인이 그대로
        clinician("tmp-d@example.com", "Passw0rdA"); // 기존 비밀번호도 그대로
        mvc.perform(get("/api/account/me").session(open)).andExpect(jsonPath("$.tempPassword").value(false));
    }

    @Test
    void listShowsClinicians() throws Exception {
        accounts.signup("tmp-b@example.com", "Passw0rdA", "나병원");
        admins.add("tmp.boss2", "Passw0rdA");
        MockHttpSession boss = login("/api/auth/login", "{\"loginId\":\"tmp.boss2\",\"password\":\"Passw0rdA\"}");

        mvc.perform(get("/api/admin/users/clinicians").session(boss)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email=='tmp-b@example.com')].work").value("나병원"));
    }

    @Test
    void unknownAccountOrNonAdminIsRefused() throws Exception {
        long id = accounts.signup("tmp-c@example.com", "Passw0rdA", null).getId();
        admins.add("tmp.boss3", "Passw0rdA");
        MockHttpSession boss = login("/api/auth/login", "{\"loginId\":\"tmp.boss3\",\"password\":\"Passw0rdA\"}");
        MockHttpSession user = clinician("tmp-c@example.com", "Passw0rdA");

        mvc.perform(post("/api/admin/users/clinicians/999999/temp-password").with(csrf()).session(boss))
                .andExpect(status().isNotFound());
        // 관리자 계정 id로는 발급할 수 없다
        long adminId = admins.list().getFirst().id();
        mvc.perform(post("/api/admin/users/clinicians/" + adminId + "/temp-password").with(csrf()).session(boss))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/admin/users/clinicians/" + id + "/temp-password").with(csrf()).session(user))
                .andExpect(status().is4xxClientError());
        mvc.perform(post("/api/admin/users/clinicians/" + id + "/temp-password").with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/users/clinicians").session(user)).andExpect(status().is4xxClientError());
    }
}
