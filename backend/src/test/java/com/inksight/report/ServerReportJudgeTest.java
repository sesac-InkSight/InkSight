package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 평가 서버에 닿지 못하거나 응답이 늦을 때. 응답 내용별 처리는 ExamReportJudgeFlowContract가 본다 */
class ServerReportJudgeTest {

    private static String codeOf(ServerReportJudge judge) {
        ServerReportJudge.Evaluation e = judge.evaluate(1, Map.of("core", Map.of("R", 20)), "초안", Map.of("a / b", "1"), "v16");
        assertThat(e.succeeded()).isFalse();
        assertThat(e.result()).isNull();
        return e.errorCode();
    }

    private static ServerReportJudge at(int port) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofMillis(300));
        return new ServerReportJudge(RestClient.builder().baseUrl("http://127.0.0.1:" + port).requestFactory(factory).build());
    }

    @Test
    void aSlowServerIsATimeout() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            try {
                done.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.close();
        });
        server.start();
        try {
            assertThat(codeOf(at(server.getAddress().getPort()))).isEqualTo("JUDGE_TIMEOUT");
        } finally {
            done.countDown();
            server.stop(0);
        }
    }

    @Test
    void aClosedPortIsAConnectionFailure() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        assertThat(codeOf(at(port))).isEqualTo("JUDGE_CONNECTION_FAILED");
    }

    @Test
    void withoutAServerAddressNothingIsCalled() {
        assertThat(codeOf(new ServerReportJudge(new AppProperties(null, null, null, null, null))))
                .isEqualTo("JUDGE_SERVER_NOT_CONFIGURED");
    }
}
