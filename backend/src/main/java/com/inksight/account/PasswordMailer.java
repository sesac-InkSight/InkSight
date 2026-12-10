package com.inksight.account;

import com.inksight.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * 임시 비밀번호 메일을 보낸다. 메일 서버는 환경 변수(SPRING_MAIL_HOST 등)로만 설정한다.
 * 메일 서버가 없으면: 개발용(inksight.mail-log-fallback=true)은 서버 로그에 남기고, 그 밖에는 실패로 알린다.
 */
@Component
public class PasswordMailer {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailer.class);

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final boolean logFallback;

    public PasswordMailer(ObjectProvider<JavaMailSender> sender,
                          @Value("${inksight.mail-from:}") String mailFrom,
                          @Value("${spring.mail.username:}") String mailUser,
                          @Value("${inksight.mail-log-fallback:false}") boolean logFallback) {
        this.sender = sender;
        this.from = mailFrom == null || mailFrom.isBlank() ? mailUser : mailFrom;
        this.logFallback = logFallback;
    }

    public void sendTempPassword(String to, String tempPassword) {
        JavaMailSender mail = sender.getIfAvailable();
        if (mail == null) {
            if (logFallback) {
                log.warn("[개발용] 메일 서버 설정이 없어 메일을 보내지 않았습니다. {} 의 임시 비밀번호: {}", to, tempPassword);
                return;
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "지금은 메일을 보낼 수 없습니다. 관리자에게 문의해 주세요.");
        }
        SimpleMailMessage m = new SimpleMailMessage();
        if (from != null && !from.isBlank()) {
            m.setFrom(from);
        }
        m.setTo(to);
        m.setSubject("[InkSight] 임시 비밀번호 안내");
        m.setText("""
                InkSight 비밀번호 찾기로 임시 비밀번호를 만들었습니다.

                임시 비밀번호: %s

                이 비밀번호로 로그인하면 새 비밀번호를 정하는 화면으로 이동합니다.
                직접 요청하지 않았다면 이 메일을 무시하지 말고 관리자에게 알려 주세요.
                """.formatted(tempPassword));
        try {
            mail.send(m);
        } catch (MailException e) {
            log.warn("임시 비밀번호 메일 발송 실패: {}", e.getMessage());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }
}
