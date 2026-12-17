package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.inksight.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * PR #31 v6 재검증: 요약표에 비유한 숫자(NaN, ±Infinity)가 들어 있을 때
 * Spring이 AI 서버로 무엇을 보내는지, AI 서버 422 INVALID_SUMMARY를 어떻게 받는지.
 */
class ReportV6NonFiniteTest {

    private static final String URL = "http://ai/internal/reports/draft";

    @ParameterizedTest(name = "summary 값 {0}")
    @ValueSource(strings = {"NaN", "Infinity", "-Infinity"})
    @DisplayName("Spring 요청 본문의 비유한 숫자 표현 기록 + AI 서버 422 → Spring 502")
    void nonFiniteSerializationAndInvalidSummaryMapping(String kind) {
        double bad = switch (kind) {
            case "NaN" -> Double.NaN;
            case "Infinity" -> Double.POSITIVE_INFINITY;
            default -> Double.NEGATIVE_INFINITY;
        };
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ServerReportAi ai = new ServerReportAi(builder.build());

        AtomicReference<String> sent = new AtomicReference<>();
        server.expect(requestTo(URL))
                .andExpect(req -> sent.set(((MockClientHttpRequest) req).getBodyAsString(StandardCharsets.UTF_8)))
                .andRespond(withStatus(HttpStatus.valueOf(422)).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":{\"code\":\"INVALID_SUMMARY\",\"message\":\"요약표에 올바르지 않은 JSON 값이 포함되어 있습니다.\"}}"));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("R", 18);
        summary.put("top", bad);
        summary.put("nested", Map.of("x", bad));
        summary.put("arr", List.of(1, bad));

        Throwable e = catchThrowable(() -> ai.draft(1, summary));

        System.out.println("[V6-NONFINITE] " + kind + " -> " + sent.get());
        assertThat(sent.get()).isNotNull();
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(((ApiException) e).getCode()).isNull();
        assertThat(e.getMessage()).isEqualTo("보고서 AI 서버가 오류를 반환했습니다.");
        server.verify();
    }
}
