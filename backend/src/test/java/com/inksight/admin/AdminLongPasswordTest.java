package com.inksight.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;

/** bcrypt 한도(72바이트)를 넘는 한글 비밀번호는 500이 아니라 이유를 알리는 400이 된다 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:adminlongpw;MODE=MySQL")
class AdminLongPasswordTest {
    @Autowired AdminService admins;

    @Test
    void passwordOver72BytesIsRefusedWithAReason() {
        assertThatThrownBy(() -> admins.add("longpw", "가".repeat(25))) // 25글자, 75바이트
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("비밀번호가 너무 깁니다");
        admins.add("maxpw", "가".repeat(24)); // 72바이트는 된다
    }
}
