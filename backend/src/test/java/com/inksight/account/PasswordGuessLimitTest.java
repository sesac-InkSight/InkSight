package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

/** 로그인한 세션이 있어도 지금 비밀번호는 5분에 5번까지만 확인한다(비밀번호 변경과 탈퇴를 합쳐서 센다). */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:guesslimit;MODE=MySQL")
class PasswordGuessLimitTest {
    @Autowired AccountService accounts;

    private static HttpStatus statusOf(Runnable action) {
        try {
            action.run();
            return HttpStatus.OK;
        } catch (ApiException e) {
            return HttpStatus.valueOf(e.getStatus().value());
        }
    }

    @Test
    void afterFiveWrongPasswordsEvenTheRightOneIsRefused() {
        accounts.signup("guess-a@example.com", "Passw0rdA", null);
        accounts.signup("guess-b@example.com", "Passw0rdA", null);

        for (int i = 0; i < 3; i++) {
            assertThat(statusOf(() -> accounts.changePassword("guess-a@example.com", "wrong1234", "NewPassw0rd")))
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        for (int i = 0; i < 2; i++) {
            assertThat(statusOf(() -> accounts.withdraw("guess-a@example.com", "wrong1234")))
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }

        assertThat(statusOf(() -> accounts.changePassword("guess-a@example.com", "Passw0rdA", "NewPassw0rd")))
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(statusOf(() -> accounts.withdraw("guess-a@example.com", "Passw0rdA")))
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(statusOf(() -> accounts.withdraw("guess-b@example.com", "Passw0rdA"))) // 다른 계정은 막히지 않는다
                .isEqualTo(HttpStatus.OK);
    }
}
