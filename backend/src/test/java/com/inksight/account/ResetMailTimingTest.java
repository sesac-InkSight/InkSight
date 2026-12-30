package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/** SES가 느려도 비밀번호 찾기 응답은 늦지 않는다(가입한 이메일인지 응답 시간으로 알 수 없다) */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:resetmailtiming;MODE=MySQL")
class ResetMailTimingTest {
    @Autowired AccountService accounts;
    @MockitoBean SesV2Client ses;

    @Test
    @SuppressWarnings("unchecked")
    void slowMailServerDoesNotSlowTheResponse() {
        accounts.signup("timing@example.com", "Passw0rdA", null);
        doAnswer(inv -> {
            Thread.sleep(1500);
            return null;
        }).when(ses).sendEmail(any(Consumer.class));

        long start = System.nanoTime();
        accounts.resetPassword("timing@example.com");
        long ms = (System.nanoTime() - start) / 1_000_000;

        assertThat(ms).isLessThan(1000); // 메일 보내기를 기다리지 않는다
        verify(ses, timeout(5000)).sendEmail(any(Consumer.class)); // 보내기는 뒤에서 실제로 일어난다
    }
}
