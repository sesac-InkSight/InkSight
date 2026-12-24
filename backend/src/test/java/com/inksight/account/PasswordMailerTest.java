package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inksight.common.ApiException;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@ExtendWith(OutputCaptureExtension.class)
class PasswordMailerTest {
    private final JavaMailSender mail = mock(JavaMailSender.class);

    @SuppressWarnings("unchecked")
    private PasswordMailer mailer(boolean fallback) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mail);
        when(mail.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        return new PasswordMailer(provider, "no-reply@example.com", "", fallback);
    }

    /** 메시지 안의 text/* 조각을 종류별로 모은다 */
    private static void collect(Part p, List<String> out) throws Exception {
        if (p.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) p.getContent();
            for (int i = 0; i < mp.getCount(); i++) {
                BodyPart b = mp.getBodyPart(i);
                collect(b, out);
            }
        } else if (p.isMimeType("text/*")) {
            out.add(p.getContentType().split(";")[0].toLowerCase() + "|" + p.getContent());
        }
    }

    @Test
    void sendsHtmlAndPlainTextWithNamedSender() throws Exception {
        mailer(false).sendResetLink("user@example.com", "https://app.example.com/reset-password?token=abc.def");

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        MimeMessage m = sent.getValue();
        assertThat(m.getSubject()).isEqualTo("[InkSight] 비밀번호 재설정 안내");
        InternetAddress from = (InternetAddress) m.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@example.com");
        assertThat(from.getPersonal()).isEqualTo("InkSight");
        assertThat(m.getAllRecipients()[0].toString()).isEqualTo("user@example.com");

        m.saveChanges(); // 실제로 보낼 때처럼 헤더를 확정한다
        List<String> parts = new ArrayList<>();
        collect(m, parts);
        String plain = parts.stream().filter(x -> x.startsWith("text/plain")).findFirst().orElseThrow();
        String html = parts.stream().filter(x -> x.startsWith("text/html")).findFirst().orElseThrow();
        for (String body : List.of(plain, html)) {
            assertThat(body).contains("https://app.example.com/reset-password?token=abc.def") // 링크가 그대로 들어간다
                    .contains("30분");
        }
        assertThat(html).contains("<a href=\"https://app.example.com/reset-password?token=abc.def\"");
    }

    @Test
    void htmlEscapesTheLink() throws Exception {
        mailer(false).sendResetLink("user@example.com", "https://x.test/?a=1&b=<2>");

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        sent.getValue().saveChanges();
        List<String> parts = new ArrayList<>();
        collect(sent.getValue(), parts);
        String html = parts.stream().filter(x -> x.startsWith("text/html")).findFirst().orElseThrow();
        assertThat(html).contains("a=1&amp;b=&lt;2&gt;").doesNotContain("<2>");
    }

    @SuppressWarnings("unchecked")
    @Test
    void withoutMailServerOnlyLogFallbackIsAvailable() {
        ObjectProvider<JavaMailSender> none = mock(ObjectProvider.class);

        assertThatThrownBy(() -> new PasswordMailer(none, "", "", false).checkAvailable())
                .isInstanceOf(ApiException.class).hasMessageContaining("지금은 메일을 보낼 수 없습니다");
        new PasswordMailer(none, "", "", true).checkAvailable();
        mailer(false).checkAvailable(); // 메일 서버가 있으면 통과
    }

    /** 링크를 아는 사람은 비밀번호를 바꿀 수 있어서, 로그에는 개발용 설정에서만 남겨야 한다 */
    @SuppressWarnings("unchecked")
    @Test
    void withoutMailServerTheLinkIsLoggedOnlyForDevelopment(CapturedOutput output) {
        ObjectProvider<JavaMailSender> none = mock(ObjectProvider.class);

        assertThatThrownBy(() -> new PasswordMailer(none, "", "", false)
                .sendResetLink("user@example.com", "https://x.test/?token=prod-secret"))
                .isInstanceOf(ApiException.class);
        assertThat(output).doesNotContain("prod-secret");

        new PasswordMailer(none, "", "", true).sendResetLink("user@example.com", "https://x.test/?token=dev-link");
        assertThat(output).contains("https://x.test/?token=dev-link");
    }

    @Test
    void sendFailureBecomesApiException() {
        PasswordMailer mailer = mailer(false);
        doThrow(new MailSendException("boom")).when(mail).send(any(MimeMessage.class));

        assertThatThrownBy(() -> mailer.sendResetLink("user@example.com", "https://app.example.com/reset-password?token=abc.def"))
                .isInstanceOf(ApiException.class).hasMessageContaining("메일을 보내지 못했습니다");
    }
}
