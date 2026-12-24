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
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 비밀번호 재설정 링크 메일을 보낸다(HTML + 일반 텍스트). 메일 서버는 환경 변수(SPRING_MAIL_HOST 등)로만 설정한다.
 * 메일 서버가 없으면: 개발용(inksight.mail-log-fallback=true)은 서버 로그에 남기고, 그 밖에는 실패로 알린다.
 */
@Component
public class PasswordMailer {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailer.class);
    private static final String NAME = "InkSight";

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

    /** 메일을 보낼 수 없는 설정이면 실패를 알린다. 뒤에서 도는 sendResetLink의 예외는 요청한 사람에게 가지 않아서 따로 확인한다 */
    public void checkAvailable() {
        if (!logFallback && sender.getIfAvailable() == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "지금은 메일을 보낼 수 없습니다.");
        }
    }

    /**
     * 뒤에서 보낸다. 요청 안에서 보내면 가입한 이메일만 응답이 느려져서, 응답 시간으로 가입 여부를 알 수 있다.
     * 그래서 보내지 못해도 요청한 사람에게는 알리지 못한다. 실패는 서버 로그에 남는다(메일 서버 설정을 확인한다).
     */
    @Async
    public void sendResetLink(String to, String link) {
        JavaMailSender mail = sender.getIfAvailable();
        if (mail == null) {
            if (logFallback) {
                log.warn("[개발용] 메일 서버 설정이 없어 메일을 보내지 않았습니다. {} 의 비밀번호 재설정 링크: {}", to, link);
                return;
            }
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일 서버가 설정되지 않아 재설정 링크를 보낼 수 없습니다.");
        }
        try {
            MimeMessage m = mail.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(m, true, "UTF-8");
            if (from != null && !from.isBlank()) {
                h.setFrom(from, NAME); // 받는 사람에게 "InkSight"라는 이름으로 보인다
            }
            h.setTo(to);
            h.setSubject("[InkSight] 비밀번호 재설정 안내");
            h.setText(text(link), html(link));
            mail.send(m);
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            log.warn("비밀번호 재설정 메일 발송 실패: {}", e.getMessage()); // 링크는 로그에 남기지 않는다
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "메일을 보내지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** HTML을 못 읽는 메일 앱을 위한 글 */
    private String text(String link) {
        return """
                InkSight 비밀번호 재설정을 요청하셨습니다.

                아래 링크에서 새 비밀번호를 정해 주세요. 링크는 %d분 동안만 쓸 수 있고, 한 번 쓰면 못 씁니다.
                %s

                직접 요청하지 않았다면 이 메일을 무시하세요. 링크를 누르기 전에는 비밀번호가 바뀌지 않습니다.
                이 메일은 발신 전용이라 답장을 받지 않습니다.
                """.formatted(ResetToken.TTL.toMinutes(), link);
    }

    /** 표와 인라인 스타일만 쓴다. 메일 앱은 외부 CSS와 스크립트를 무시한다 */
    private String html(String link) {
        String url = HtmlUtils.htmlEscape(link);
        return """
                <!DOCTYPE html>
                <html lang="ko"><body style="margin:0;padding:24px;background:#f4f5f7;font-family:'Malgun Gothic','Apple SD Gothic Neo',sans-serif;color:#1f2933;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center">
                <table role="presentation" width="480" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:8px;padding:32px;">
                <tr><td style="font-size:20px;font-weight:bold;padding-bottom:16px;">Ink<span style="color:#4f46e5;">Sight</span></td></tr>
                <tr><td style="font-size:15px;line-height:1.6;padding-bottom:8px;">비밀번호 재설정을 요청하셨습니다.<br>아래 버튼을 눌러 새 비밀번호를 정해 주세요.</td></tr>
                <tr><td align="center" style="padding:24px 0 8px;"><a href="%s" style="display:inline-block;padding:12px 28px;background:#4f46e5;color:#ffffff;text-decoration:none;border-radius:6px;font-size:15px;">비밀번호 재설정</a></td></tr>
                <tr><td style="font-size:13px;line-height:1.6;color:#667085;padding-top:16px;">링크는 %d분 동안만 쓸 수 있고, 한 번 쓰면 못 씁니다.<br>버튼이 눌리지 않으면 아래 주소를 브라우저에 붙여 넣어 주세요.<br><span style="word-break:break-all;">%s</span></td></tr>
                <tr><td style="font-size:12px;line-height:1.6;color:#667085;padding-top:24px;">직접 요청하지 않았다면 이 메일을 무시하세요. 링크를 누르기 전에는 비밀번호가 바뀌지 않습니다.<br>이 메일은 발신 전용이라 답장을 받지 않습니다.</td></tr>
                </table></td></tr></table></body></html>
                """.formatted(url, ResetToken.TTL.toMinutes(), url);
    }
}
