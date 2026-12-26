package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** 메일 서버가 멈춰도 끝없이 기다리지 않는다. 환경 변수처럼 따로 준 SMTP 설정과도 함께 적용된다 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:mailtimeout;MODE=MySQL",
        "spring.mail.host=localhost", "spring.mail.properties.mail.smtp.auth=true"})
class MailTimeoutTest {
    @Autowired JavaMailSender sender;

    @Test
    void smtpHasTimeouts() {
        assertThat(((JavaMailSenderImpl) sender).getJavaMailProperties())
                .containsEntry("mail.smtp.connectiontimeout", "5000")
                .containsEntry("mail.smtp.timeout", "10000")
                .containsEntry("mail.smtp.writetimeout", "10000")
                .containsEntry("mail.smtp.auth", "true");
    }
}
