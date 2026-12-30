package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/**
 * 실제 운영 생성자 ServerReportAi(AppProperties)가 X-Internal-Token을 어떻게 보내는지
 * 127.0.0.1 임시 HTTP 서버로 확인한다. 서버는 AI 서버 미들웨어처럼 토큰이 다르면 401을 돌려준다.
 */
class ServerReportAiTokenTest {
    private static final String SECRET = "isolated-secret-" + System.nanoTime();
    private static final String REPLY = "{\"content\":\"초안\",\"model\":\"fake-report\",\"promptVersion\":\"v4\","
            + "\"evidenceScores\":[{\"section\":\"핵심\",\"scores\":[{\"name\":\"R\",\"value\":17}]}]}";

    /** 사용자 문구: 관리자 문의만. AI_SERVER_TOKEN 설정 확인 안내는 서버 로그에만 남는다. */
    private static final String AUTH_FAILED_MSG = "AI 서비스 연결에 문제가 발생했습니다. 관리자에게 문의해 주세요.";

    private HttpServer server;
    private final List<List<String>> received = Collections.synchronizedList(new ArrayList<>());
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/internal/reports/draft", ex -> {
            List<String> got = ex.getRequestHeaders().get("X-Internal-Token");
            received.add(got == null ? null : List.copyOf(got));
            boolean ok = got != null && got.size() == 1 && got.get(0).trim().equals(SECRET);
            byte[] body = (ok ? REPLY : "{\"message\":\"인증이 필요합니다.\"}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(ok ? 200 : 401, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        logger = (Logger) LoggerFactory.getLogger(ServerReportAi.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        logger.detachAppender(logs);
    }

    private ServerReportAi real(String token) {
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        AppProperties.Ai ai = new AppProperties.Ai("server", url, 10, null, null, token);
        return new ServerReportAi(new AppProperties(null, null, null, null, ai), null);
    }

    private static Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("R", 17);
        return m;
    }

    private void assertNoSecretInLogs() {
        for (ILoggingEvent e : logs.list) {
            assertThat(e.getFormattedMessage()).doesNotContain(SECRET);
        }
    }

    @Test
    void correctTokenSentOnceAndDraftCreated() {
        ReportAi.Draft d = real(SECRET).draft(1, summary());
        assertThat(d.model()).isEqualTo("fake-report");
        assertThat(received).containsExactly(List.of(SECRET));
        assertNoSecretInLogs();
    }

    @Test
    void lineBreakAroundTokenIsRemovedAndBadTokenIsRejectedWithoutItsValue() {
        real(SECRET + "\r\n").draft(1, summary());
        assertThat(received).containsExactly(List.of(SECRET));
        assertThatThrownBy(() -> real(SECRET + "\r" + SECRET))
                .isInstanceOf(IllegalStateException.class).hasMessageNotContaining(SECRET);
    }

    @Test
    void tokenHeaderSentOnEveryRequest() {
        ServerReportAi ai = real(SECRET);
        ai.draft(1, summary());
        ai.draft(2, summary());
        assertThat(received).containsExactly(List.of(SECRET), List.of(SECRET));
    }

    @Test
    void nullTokenSendsNoHeaderAndAuthFailureBlocks() {
        assertThatThrownBy(() -> real(null).draft(1, summary()))
                .isInstanceOf(ApiException.class).hasMessage(AUTH_FAILED_MSG)  // PR #31 추가 수정: 401 → 503 AI_SERVER_AUTH_FAILED
                .satisfies(x -> assertThat(((ApiException) x).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                .satisfies(x -> assertThat(((ApiException) x).getCode()).isEqualTo("AI_SERVER_AUTH_FAILED"));
        assertThat(received).containsExactly((List<String>) null);
        assertThat(logs.list).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("AI_SERVER_TOKEN"));
    }

    @Test
    void emptyTokenSendsNoHeader() {
        assertThatThrownBy(() -> real("").draft(1, summary())).isInstanceOf(ApiException.class);
        assertThat(received).containsExactly((List<String>) null);
    }

    @Test
    void blankTokenSendsNoHeader() {
        assertThatThrownBy(() -> real("   ").draft(1, summary())).isInstanceOf(ApiException.class);
        assertThat(received).containsExactly((List<String>) null);
    }

    @Test
    void wrongTokenRejectedAndNotLogged() {
        assertThatThrownBy(() -> real("wrong-" + SECRET.hashCode()).draft(1, summary()))
                .isInstanceOf(ApiException.class).hasMessage(AUTH_FAILED_MSG)  // PR #31 추가 수정: 401 → 503 AI_SERVER_AUTH_FAILED
                .satisfies(x -> assertThat(((ApiException) x).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                .satisfies(x -> assertThat(((ApiException) x).getCode()).isEqualTo("AI_SERVER_AUTH_FAILED"));
        assertThat(logs.list).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("401"));
        // 설정 확인 안내(AI_SERVER_TOKEN)는 로그에만 있고 토큰 값은 없다
        assertThat(logs.list).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("AI_SERVER_TOKEN"));
        assertNoSecretInLogs();
        for (ILoggingEvent e : logs.list) {
            assertThat(e.getFormattedMessage()).doesNotContain("wrong-");
        }
        assertThatThrownBy(() -> real("wrong2-" + SECRET).draft(1, summary()))
                .satisfies(x -> assertThat(x.getMessage()).doesNotContain(SECRET, "wrong2-", "AI_SERVER_TOKEN"));
        assertNoSecretInLogs();
    }

    @Test
    void paddedTokenIsSentAsHeader() {
        // 앞뒤 공백 처리: 무엇이 전달되는지 관찰한다(HTTP 수신 측은 보통 앞뒤 공백을 잘라 읽는다)
        ReportAi.Draft d = real("  " + SECRET + "  ").draft(1, summary());
        assertThat(d.model()).isEqualTo("fake-report");
        assertThat(received.get(0)).hasSize(1);
        System.out.println("PADDED_TOKEN_RECEIVED_LEN=" + received.get(0).get(0).length() + " expectedTrimmed=" + SECRET.length());
    }
}
