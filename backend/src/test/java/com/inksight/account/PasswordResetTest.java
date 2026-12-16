package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.inksight.admin.AdminUser;
import com.inksight.common.ApiException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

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
        assertThat(accounts.login("reset-a@example.com", "Passw0rdA")).isNotNull(); // 남이 요청해도 기존 비밀번호는 그대로
    }

    @Test
    void unknownEmailGetsNoMailAndNoError() {
        accounts.resetPassword("nobody-reset@example.com");

        verifyNoInteractions(mailer);
    }

    @Test
    void linkSetsNewPasswordOnceOnly() {
        accounts.signup("reset-b@example.com", "Passw0rdA", null);
        accounts.resetPassword("reset-b@example.com");
        String token = tokenFrom("reset-b@example.com");

        accounts.confirmReset(token, "NewPassw0rd1");

        assertThat(accounts.login("reset-b@example.com", "NewPassw0rd1")).isNotNull();
        assertThatThrownBy(() -> accounts.login("reset-b@example.com", "Passw0rdA")).isInstanceOf(ApiException.class);
        // 같은 링크를 다시 쓸 수 없다(비밀번호가 바뀌어 서명이 맞지 않는다)
        assertThatThrownBy(() -> accounts.confirmReset(token, "Another0ne2")).isInstanceOf(ApiException.class);
    }

    @Test
    void expiredOrTamperedTokensAreRejected() {
        AdminUser u = accounts.signup("reset-c@example.com", "Passw0rdA", null);
        String expired = tokens.issue(u, Duration.ofSeconds(-1));
        String ok = tokens.issue(u);
        String tampered = ok.substring(0, ok.length() - 2) + (ok.endsWith("AA") ? "BB" : "AA");

        for (String bad : new String[] {expired, tampered, "garbage", "a.b", ""}) {
            assertThatThrownBy(() -> accounts.confirmReset(bad, "NewPassw0rd1")).isInstanceOf(ApiException.class);
        }
        assertThat(accounts.login("reset-c@example.com", "Passw0rdA")).isNotNull();
    }
}
