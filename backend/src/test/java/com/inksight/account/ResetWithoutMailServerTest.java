package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 메일 서버 설정이 없는 운영 서버는 비밀번호 찾기를 성공으로 안내하지 않는다 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:resetnomail;MODE=MySQL", "inksight.mail-log-fallback=false"})
class ResetWithoutMailServerTest {
    @Autowired AccountService accounts;

    @Test
    void registeredAndUnknownEmailsBothGetTheSameError() {
        accounts.signup("nomail@example.com", "Passw0rdA", null);

        for (String email : new String[] {"nomail@example.com", "nobody-nomail@example.com"}) {
            assertThatThrownBy(() -> accounts.resetPassword(email))
                    .isInstanceOf(ApiException.class).hasMessageContaining("지금은 메일을 보낼 수 없습니다");
        }
    }
}
