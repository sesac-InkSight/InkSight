package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inksight.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendEmailResponse;
import software.amazon.awssdk.services.sesv2.model.SesV2Exception;

@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("unchecked")
class PasswordMailerTest {
    private static final String LINK = "https://app.example.com/reset-password?token=abc.def";
    private final List<SendEmailRequest> sent = new ArrayList<>();

    private static PasswordMailer mailer(SesV2Client ses, boolean fallback) {
        ObjectProvider<SesV2Client> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(ses);
        return new PasswordMailer(provider, "no-reply@example.com", fallback);
    }

    /** 보낸 요청을 sent에 모은다 */
    private SesV2Client ses() {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(Consumer.class))).thenAnswer(inv -> {
            SendEmailRequest.Builder b = SendEmailRequest.builder();
            inv.<Consumer<SendEmailRequest.Builder>>getArgument(0).accept(b);
            sent.add(b.build());
            return SendEmailResponse.builder().messageId("test").build();
        });
        return ses;
    }

    private static SesV2Client failing(RuntimeException e) {
        SesV2Client ses = mock(SesV2Client.class);
        when(ses.sendEmail(any(Consumer.class))).thenThrow(e);
        return ses;
    }

    @Test
    void sendsHtmlAndPlainTextWithNamedSender() {
        mailer(ses(), false).sendResetLink("user@example.com", LINK);

        assertThat(sent).hasSize(1);
        SendEmailRequest r = sent.getFirst();
        assertThat(r.fromEmailAddress()).isEqualTo("InkSight <no-reply@example.com>");
        assertThat(r.destination().toAddresses()).containsExactly("user@example.com");
        assertThat(r.content().simple().subject().data()).isEqualTo("[InkSight] 비밀번호 재설정 안내");
        assertThat(r.content().simple().subject().charset()).isEqualTo("UTF-8");
        Body body = r.content().simple().body();
        assertThat(body.text().data()).contains(LINK).contains("30분");
        assertThat(body.text().charset()).isEqualTo("UTF-8");
        assertThat(body.html().data()).contains("<a href=\"" + LINK + "\"").contains("30분");
        assertThat(body.html().charset()).isEqualTo("UTF-8");
    }

    @Test
    void htmlEscapesTheLink() {
        mailer(ses(), false).sendResetLink("user@example.com", "https://x.test/?a=1&b=<2>");

        assertThat(sent.getFirst().content().simple().body().html().data())
                .contains("a=1&amp;b=&lt;2&gt;").doesNotContain("<2>");
    }

    @Test
    void withoutSesOnlyLogFallbackIsAvailable() {
        assertThatThrownBy(() -> mailer(null, false).checkAvailable())
                .isInstanceOf(ApiException.class).hasMessageContaining("지금은 메일을 보낼 수 없습니다");
        mailer(null, true).checkAvailable();
        mailer(ses(), false).checkAvailable(); // SES가 있으면 통과
    }

    /** 링크를 아는 사람은 비밀번호를 바꿀 수 있어서, 로그에는 개발용 설정에서만 남겨야 한다 */
    @Test
    void withoutSesTheLinkIsLoggedOnlyForDevelopment(CapturedOutput output) {
        mailer(null, false).sendResetLink("user@example.com", "https://x.test/?token=prod-secret");
        assertThat(output).contains("메일(SES)이 설정되지 않아").doesNotContain("prod-secret");

        mailer(null, true).sendResetLink("user@example.com", "https://x.test/?token=dev-link");
        assertThat(output).contains("https://x.test/?token=dev-link");
    }

    /** 권한이 없거나 샌드박스라 거절되면 원인 코드는 남기고, 링크와 받는 사람 이메일은 남기지 않는다 */
    @Test
    void rejectionIsLoggedWithoutTheLinkOrRecipient(CapturedOutput output) {
        SesV2Client ses = failing(SesV2Exception.builder().statusCode(403)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("AccessDeniedException")
                        .errorMessage("not authorized: user@example.com").build()).build());

        mailer(ses, true).sendResetLink("user@example.com", LINK); // 개발용 설정이어도 남기지 않는다

        assertThat(output).contains("메일 발송 실패: SES AccessDeniedException (HTTP 403")
                .doesNotContain("abc.def").doesNotContain("user@example.com");
    }

    @Test
    void connectionFailureIsLoggedWithoutTheLink(CapturedOutput output) {
        mailer(failing(SdkClientException.create("boom")), false).sendResetLink("user@example.com", LINK);

        assertThat(output).contains("메일 발송 실패: boom").doesNotContain("abc.def");
    }
}
