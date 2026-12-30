package com.inksight.account;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.sesv2.SesV2Client;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:mailexecutortest;MODE=MySQL")
class ResetMailExecutorTest {
    @Autowired
    private PasswordMailer mailer;
    /** 뒤 작업이 쓰는 기본 실행기 */
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private ThreadPoolTaskExecutor shared;
    @MockitoBean
    private SesV2Client ses;

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("다른 작업이 기본 작업 스레드를 모두 쓰고 있어도 재설정 메일은 바로 나간다")
    void resetMailDoesNotWaitForSharedExecutor() {
        CountDownLatch busy = new CountDownLatch(1);
        try {
            for (int i = 0; i < shared.getCorePoolSize(); i++) {
                shared.execute(() -> {
                    try {
                        busy.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }

            mailer.sendResetLink("a@hospital.com", "http://localhost:3000/reset-password?token=t");

            verify(ses, timeout(3000)).sendEmail(any(Consumer.class));
        } finally {
            busy.countDown();
        }
    }
}
