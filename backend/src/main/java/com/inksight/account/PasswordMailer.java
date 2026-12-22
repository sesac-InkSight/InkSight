package com.inksight.account;

import com.inksight.common.ApiException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 임시 비밀번호 메일을 보낸다(HTML + 일반 텍스트). 메일 서버는 환경 변수(SPRING_MAIL_HOST 등)로만 설정한다.
 * 메일 서버가 없으면: 개발용(inksight.mail-log-fallback=true)은 서버 로그에 남기고, 그 밖에는 실패로 알린다.
 */
@Component
public class PasswordMailer {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailer.class);
    private static final String NAME = "InkSight";

    private final ObjectProvider<JavaMailSender> sender;
    private final String from;
    private final boolean logFallback;
    private final String loginUrl;

    public PasswordMailer(ObjectProvider<JavaMailSender> sender,
                          @Value("${inksight.mail-from:}") String mailFrom,
                          @Value("${spring.mail.username:}") String mailUser,
                          @Value("${inksight.mail-log-fallback:false}") boolean logFallback,
                          @Value("${inksight.frontend-url:${inksight.cors-origins:http://localhost:3000}}") String frontend) {
        this.sender = sender;
        this.from = mailFrom == null || mailFrom.isBlank() ? mailUser : mailFrom;
        this.logFallback = logFallback;
        this.loginUrl = frontend.split(",")[0].trim().replaceAll("/+$", "") + "/login";
    }

    public void sendTempPassword(String to, String password) {
        JavaMailSender mail = sender.getIfAvailable();
        if (mail == null) {
            if (logFallback) {
                log.warn("[개발용] 메일 서버 설정이 없어 메일을 보내지 않았습니다. {} 의 임시 비밀번호: {}", to, password);
                return;
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일 서버가 설정되지 않아 임시 비밀번호를 보낼 수 없습니다.");
        }
        try {
            MimeMessage m = mail.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(m, true, "UTF-8");
            if (from != null && !from.isBlank()) {
                h.setFrom(from, NAME); // 받는 사람에게 "InkSight"라는 이름으로 보인다
            }
            h.setTo(to);
            h.setSubject("[InkSight] 임시 비밀번호 안내");
            h.setText(text(password), html(password));
            mail.send(m);
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            log.warn("임시 비밀번호 메일 발송 실패: {}", e.getMessage()); // 비밀번호는 로그에 남기지 않는다
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** HTML을 못 읽는 메일 앱을 위한 글 */
    private String text(String password) {
        return """
                InkSight 임시 비밀번호를 보내 드립니다.

                임시 비밀번호: %s

                이 비밀번호로 로그인하면 마이페이지로 이동합니다. 바로 새 비밀번호로 바꿔 주세요.
                로그인: %s

                비밀번호 변경을 요청하지 않았다면 InkSight 관리자에게 알려 주세요.
                이 메일은 발신 전용이라 답장을 받지 않습니다.
                """.formatted(password, loginUrl);
    }

    /** 표와 인라인 스타일만 쓴다. 메일 앱은 외부 CSS와 스크립트를 무시한다 */
    private String html(String password) {
        String pw = HtmlUtils.htmlEscape(password);
        String url = HtmlUtils.htmlEscape(loginUrl);
        return """
                <!DOCTYPE html>
                <html lang="ko"><body style="margin:0;padding:24px;background:#f4f5f7;font-family:'Malgun Gothic','Apple SD Gothic Neo',sans-serif;color:#1f2933;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center">
                <table role="presentation" width="480" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:8px;padding:32px;">
                <tr><td style="font-size:20px;font-weight:bold;padding-bottom:16px;">Ink<span style="color:#4f46e5;">Sight</span></td></tr>
                <tr><td style="font-size:15px;line-height:1.6;padding-bottom:16px;">임시 비밀번호를 보내 드립니다.<br>이 비밀번호로 로그인하면 마이페이지로 이동하고, 바로 새 비밀번호로 바꾸실 수 있습니다.</td></tr>
                <tr><td align="center" style="padding:16px;background:#f4f5f7;border-radius:6px;font-family:Consolas,Menlo,monospace;font-size:22px;letter-spacing:2px;font-weight:bold;">%s</td></tr>
                <tr><td align="center" style="padding:24px 0 8px;"><a href="%s" style="display:inline-block;padding:12px 28px;background:#4f46e5;color:#ffffff;text-decoration:none;border-radius:6px;font-size:15px;">InkSight 로그인</a></td></tr>
                <tr><td style="font-size:12px;line-height:1.6;color:#667085;padding-top:24px;">비밀번호 변경을 요청하지 않았다면 InkSight 관리자에게 알려 주세요.<br>이 메일은 발신 전용이라 답장을 받지 않습니다.</td></tr>
                </table></td></tr></table></body></html>
                """.formatted(pw, url);
    }
}
