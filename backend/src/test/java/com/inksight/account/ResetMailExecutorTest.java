package com.inksight.account;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:mailexecutortest;MODE=MySQL")
class ResetMailExecutorTest {
    @Autowired
    private PasswordMailer mailer;
    /** 사진 읽기(OcrService.run)가 쓰는 기본 실행기 */
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private ThreadPoolTaskExecutor shared;
    @MockitoBean
    private JavaMailSender mail;

    @Test
    @DisplayName("사진 읽기가 기본 작업 스레드를 모두 쓰고 있어도 재설정 메일은 바로 나간다")
    void resetMailDoesNotWaitForSharedExecutor() {
        when(mail.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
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

            verify(mail, timeout(3000)).send(any(MimeMessage.class));
        } finally {
            busy.countDown();
        }
    }
}
