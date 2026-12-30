package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.inksight.admin.AdminUser;
import com.inksight.common.ApiException;
import java.time.Duration;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:resettest;MODE=MySQL")
class PasswordResetTest {
    @Autowired AccountService accounts;
    @Autowired ResetToken tokens;
    @MockitoBean PasswordMailer mailer;

    private String tokenFrom(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendResetLink(eq(email), link.capture());
        assertThat(link.getValue()).startsWith("http://localhost:3000/reset-password?token=");
        return link.getValue().substring(link.getValue().indexOf("token=") + 6);
    }

    @Test
    void requestingAResetDoesNotChangeThePassword() {
        accounts.signup("reset-a@example.com", "Passw0rdA", null);

        accounts.resetPassword("reset-a@example.com");

        tokenFrom("reset-a@example.com");
        assertThat(accounts.login("reset-a@example.com", "Passw0rdA", "10.0.0.1")).isNotNull(); // 남이 요청해도 기존 비밀번호는 그대로
    }

    @Test
    void unknownEmailGetsNoMailAndNoError() {
        accounts.resetPassword("nobody-reset@example.com");

        verify(mailer, never()).sendResetLink(any(), any());
    }

    @Test
    void linkSetsNewPasswordOnceOnly() {
        accounts.signup("reset-b@example.com", "Passw0rdA", null);
        accounts.resetPassword("reset-b@example.com");
        String token = tokenFrom("reset-b@example.com");

        accounts.confirmReset(token, "NewPassw0rd1");

        assertThat(accounts.login("reset-b@example.com", "NewPassw0rd1", "10.0.0.1")).isNotNull();
        assertThatThrownBy(() -> accounts.login("reset-b@example.com", "Passw0rdA", "10.0.0.1")).isInstanceOf(ApiException.class);
        // 같은 링크를 다시 쓸 수 없다(비밀번호가 바뀌어 서명이 맞지 않는다)
        assertThatThrownBy(() -> accounts.confirmReset(token, "Another0ne2")).isInstanceOf(ApiException.class);
    }

    @Test
    void expiredOrTamperedTokensAreRejected() {
        AdminUser u = accounts.signup("reset-c@example.com", "Passw0rdA", null);
        String expired = tokens.issue(u, Duration.ofSeconds(-1));
        String ok = tokens.issue(u);
        String tampered = ok.substring(0, ok.length() - 2) + (ok.endsWith("AA") ? "BB" : "AA");

        String brokenSignature = ok.substring(0, ok.indexOf('.')) + ".!!!"; // 내용은 맞고 서명만 Base64가 아닌 링크
        for (String bad : new String[] {expired, tampered, brokenSignature, "garbage", "a.b", ""}) {
            assertThatThrownBy(() -> accounts.confirmReset(bad, "NewPassw0rd1")).isInstanceOf(ApiException.class);
        }
        assertThat(accounts.login("reset-c@example.com", "Passw0rdA", "10.0.0.1")).isNotNull();
    }

    @Test
    void resettingThePasswordLiftsTheLoginLock() {
        AdminUser u = accounts.signup("locked-a@example.com", "Passw0rdA", null);
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> accounts.login("locked-a@example.com", "wrong1234", "10.0.1.1"))
                    .isInstanceOf(ApiException.class);
        }
        assertThatThrownBy(() -> accounts.login("locked-a@example.com", "Passw0rdA", "10.0.1.1"))
                .hasMessageContaining("5분 뒤");

        accounts.confirmReset(tokens.issue(u), "NewPassw0rd1");

        assertThat(accounts.login("locked-a@example.com", "NewPassw0rd1", "10.0.1.1")).isNotNull();
    }

    @Test
    void changePasswordRefusesAWrongOrUnchangedPasswordAndKeepsTheOldOne() {
        accounts.signup("change-refused@example.com", "Passw0rdA", null);

        assertThatThrownBy(() -> accounts.changePassword("change-refused@example.com", "wrong1234", "NewPassw0rd1"))
                .hasMessage("지금 비밀번호가 맞지 않습니다.");
        assertThatThrownBy(() -> accounts.changePassword("change-refused@example.com", "Passw0rdA", "Passw0rdA"))
                .hasMessage("지금 비밀번호와 다른 비밀번호를 입력해 주세요.");
        assertThat(accounts.login("change-refused@example.com", "Passw0rdA", "10.0.0.9")).isNotNull();
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        accounts.signup("logout-a@example.com", "Passw0rdA", null);
        MockHttpSession here = login("logout-a@example.com", "Passw0rdA");

        mvc.perform(post("/api/account/logout").with(csrf()).session(here))
                .andExpect(status().isOk()).andExpect(jsonPath("$.loggedIn").value(false));

        assertThat(here.isInvalid()).isTrue();
    }

    @Autowired MockMvc mvc;

    private MockHttpSession login(String email, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/login").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        return session;
    }

    private void assertLoggedIn(MockHttpSession session, boolean expected) throws Exception {
        mvc.perform(get("/api/account/me").session(session)).andExpect(jsonPath("$.loggedIn").value(expected));
    }

    @Test
    void resetLinkPageCanConfirmWithoutLogin() throws Exception {
        // 비밀번호를 잊은 사람은 로그아웃 상태다. 잘못된 링크는 400이어야 하고, 401(로그인 필요)이면 안 된다
        mvc.perform(post("/api/account/password/reset/confirm").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"garbage\",\"newPassword\":\"NewPassw0rd1\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/account/password/reset").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"nobody-open@example.com\"}")).andExpect(status().isOk());
    }

    @Test
    void resetEndsAlreadyOpenSessionsButNotTheNextLogin() throws Exception {
        AdminUser u = accounts.signup("reset-d@example.com", "Passw0rdA", null);
        MockHttpSession open = login("reset-d@example.com", "Passw0rdA");
        assertLoggedIn(open, true);

        accounts.confirmReset(tokens.issue(u), "NewPassw0rd1");

        assertLoggedIn(open, false); // 재설정 전에 열려 있던 세션은 끊긴다
        assertLoggedIn(login("reset-d@example.com", "NewPassw0rd1"), true); // 새 비밀번호로 다시 로그인하면 된다
    }

    @Test
    void anotherAccountsSessionIsNotAffected() throws Exception {
        AdminUser a = accounts.signup("reset-e@example.com", "Passw0rdA", null);
        accounts.signup("reset-f@example.com", "Passw0rdA", null);
        MockHttpSession other = login("reset-f@example.com", "Passw0rdA");

        accounts.confirmReset(tokens.issue(a), "NewPassw0rd1");

        assertLoggedIn(other, true);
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
