package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

/** 로그인한 관리자 세션이 있어도 지금 비밀번호는 5분에 5번까지만 확인한다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminguess;MODE=MySQL")
class AdminPasswordGuessLimitTest {
    @Autowired AdminService admins;

    private HttpStatus change(String id, String current) {
        try {
            admins.changePassword(id, current, "newpass1234");
            return HttpStatus.OK;
        } catch (ApiException e) {
            return e.getStatus();
        }
    }

    @Test
    void afterFiveWrongPasswordsEvenTheRightOneIsRefused() {
        admins.add("guess-a", "test1234");
        admins.add("guess-b", "test1234");

        for (int i = 0; i < 5; i++) {
            assertThat(change("guess-a", "wrong1234")).isEqualTo(HttpStatus.BAD_REQUEST);
        }

        assertThat(change("guess-a", "test1234")).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(change("guess-b", "test1234")).isEqualTo(HttpStatus.OK); // 다른 관리자는 막히지 않는다
    }
}
