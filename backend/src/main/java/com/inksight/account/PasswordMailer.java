package com.inksight.account;

import com.inksight.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Content;

/**
 * 비밀번호 재설정 링크와 가입 인증 링크 메일을 보낸다(HTML + 일반 텍스트). Amazon SES로 보낸다({@link SesConfig}).
 * SES 설정이 없으면: 개발용(inksight.mail-log-fallback=true)은 서버 로그에 남기고, 그 밖에는 실패로 알린다.
 */
@Component
public class PasswordMailer {
    private static final Logger log = LoggerFactory.getLogger(PasswordMailer.class);
    private static final String NAME = "InkSight";

    private final ObjectProvider<SesV2Client> ses;
    private final String from;
    private final boolean logFallback;

    public PasswordMailer(ObjectProvider<SesV2Client> ses,
                          @Value("${inksight.mail-from:}") String mailFrom,
                          @Value("${inksight.mail-log-fallback:false}") boolean logFallback) {
        this.ses = ses;
        this.from = mailFrom;
        this.logFallback = logFallback;
    }

    /** 메일을 보낼 수 없는 설정이면 실패를 알린다. 뒤에서 도는 sendResetLink의 예외는 요청한 사람에게 가지 않아서 따로 확인한다 */
    public void checkAvailable() {
        if (!logFallback && ses.getIfAvailable() == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "지금은 메일을 보낼 수 없습니다.");
        }
    }

    /**
     * 뒤에서 보낸다. 요청 안에서 보내면 가입한 이메일만 응답이 느려져서, 응답 시간으로 가입 여부를 알 수 있다.
     * 그래서 보내지 못해도 요청한 사람에게는 알리지 못한다. 실패는 서버 로그에 남는다(SES 설정과 권한을 확인한다).
     */
    @Async("mailExecutor")
    public void sendResetLink(String to, String link) {
        send(RESET, to, link);
    }

    /** 가입 인증 링크. sendResetLink와 같은 이유로 뒤에서 보낸다 */
    @Async("mailExecutor")
    public void sendVerifyLink(String to, String link) {
        send(VERIFY, to, link);
    }

    /** 메일마다 다른 문구 */
    private record Letter(String name, String intro, String action, String limit, String ignore) {}

    private static final Letter RESET = new Letter("비밀번호 재설정", "비밀번호 재설정을 요청하셨습니다.", "새 비밀번호를 정해 주세요.",
            "링크는 " + ResetToken.TTL.toMinutes() + "분 동안만 쓸 수 있고, 한 번 쓰면 못 씁니다.",
            "직접 요청하지 않았다면 이 메일을 무시하세요. 링크를 누르기 전에는 비밀번호가 바뀌지 않습니다.");
    private static final Letter VERIFY = new Letter("이메일 인증", "이 이메일로 회원가입을 요청하셨습니다.", "로그인하면 가입이 끝납니다.",
            "링크는 " + ResetToken.VERIFY_TTL.toHours() + "시간 동안 쓸 수 있습니다.",
            "직접 가입하지 않았다면 이 메일을 무시하세요. 인증하기 전에는 이 계정을 쓸 수 없습니다.");

    private void send(Letter letter, String to, String link) {
        SesV2Client client = ses.getIfAvailable();
        if (client == null) {
            if (logFallback) {
                log.warn("[개발용] 메일(SES) 설정이 없어 메일을 보내지 않았습니다. {} 의 {} 링크: {}", to, letter.name(), link);
            } else {
                log.warn("메일(SES)이 설정되지 않아 {} 메일을 보내지 못했습니다.", letter.name()); // 링크는 로그에 남기지 않는다
            }
            return;
        }
        try {
            client.sendEmail(r -> r
                    .fromEmailAddress(NAME + " <" + from + ">") // 받는 사람에게 "InkSight"라는 이름으로 보인다
                    .destination(d -> d.toAddresses(to))
                    .content(c -> c.simple(m -> m
                            .subject(utf8("[InkSight] " + letter.name() + " 안내"))
                            .body(b -> b.text(utf8(text(letter, link))).html(utf8(html(letter, link)))))));
        } catch (AwsServiceException e) {
            // SES 오류 문장에는 받는 사람 이메일이 들어올 수 있어 코드만 남긴다. 링크도 남기지 않는다
            log.warn("{} 메일 발송 실패: SES {} (HTTP {}, 요청 {})", letter.name(),
                    e.awsErrorDetails() == null ? "알 수 없는 오류" : e.awsErrorDetails().errorCode(), e.statusCode(), e.requestId());
        } catch (SdkException e) {
            // SES에 닿지 못했거나 자격 증명(서버의 EC2 역할)이 없다
            log.warn("{} 메일 발송 실패: {}", letter.name(), e.getMessage());
        }
    }

    private static Content utf8(String data) {
        return Content.builder().data(data).charset("UTF-8").build();
    }

    /** HTML을 못 읽는 메일 앱을 위한 글 */
    private String text(Letter letter, String link) {
        return """
                InkSight입니다. %s

                아래 링크를 눌러 %s %s
                %s

                %s
                이 메일은 발신 전용이라 답장을 받지 않습니다.
                """.formatted(letter.intro(), letter.action(), letter.limit(), link, letter.ignore());
    }

    /** 표와 인라인 스타일만 쓴다. 메일 앱은 외부 CSS와 스크립트를 무시한다 */
    private String html(Letter letter, String link) {
        String url = HtmlUtils.htmlEscape(link);
        return """
                <!DOCTYPE html>
                <html lang="ko"><body style="margin:0;padding:24px;background:#f4f5f7;font-family:'Malgun Gothic','Apple SD Gothic Neo',sans-serif;color:#1f2933;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center">
                <table role="presentation" width="480" cellpadding="0" cellspacing="0" style="max-width:480px;background:#ffffff;border-radius:8px;padding:32px;">
                <tr><td style="font-size:20px;font-weight:bold;padding-bottom:16px;">Ink<span style="color:#4f46e5;">Sight</span></td></tr>
                <tr><td style="font-size:15px;line-height:1.6;padding-bottom:8px;">%s<br>아래 버튼을 눌러 %s</td></tr>
                <tr><td align="center" style="padding:24px 0 8px;"><a href="%s" style="display:inline-block;padding:12px 28px;background:#4f46e5;color:#ffffff;text-decoration:none;border-radius:6px;font-size:15px;">%s</a></td></tr>
                <tr><td style="font-size:13px;line-height:1.6;color:#667085;padding-top:16px;">%s<br>버튼이 눌리지 않으면 아래 주소를 브라우저에 붙여 넣어 주세요.<br><span style="word-break:break-all;">%s</span></td></tr>
                <tr><td style="font-size:12px;line-height:1.6;color:#667085;padding-top:24px;">%s<br>이 메일은 발신 전용이라 답장을 받지 않습니다.</td></tr>
                </table></td></tr></table></body></html>
                """.formatted(letter.intro(), letter.action(), url, letter.name(), letter.limit(), url, letter.ignore());
    }
}
