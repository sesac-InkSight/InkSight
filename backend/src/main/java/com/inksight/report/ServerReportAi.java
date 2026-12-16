
package com.inksight.report;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.inksight.common.AppProperties;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Python AI 서버에 보고서 초안 생성을 요청한다.
 */
@Component
@ConditionalOnProperty(
        prefix = "inksight.ai",
        name = "report-provider",
        havingValue = "server"
)
public class ServerReportAi implements ReportAi {

    private static final Logger log =
            LoggerFactory.getLogger(ServerReportAi.class);

    private final RestClient http;

    @Autowired
    public ServerReportAi(AppProperties props) {
        AppProperties.Ai ai = props.aiOrDefault();

        if (ai.serverUrl() == null || ai.serverUrl().isBlank()) {
            throw new IllegalStateException(
                    "inksight.ai.server-url(AI_SERVER_URL)이 비어 있습니다."
            );
        }

        JdkClientHttpRequestFactory factory =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .connectTimeout(Duration.ofSeconds(5))
                                .build()
                );

        factory.setReadTimeout(Duration.ofSeconds(ai.timeout()));

        RestClient.Builder builder = RestClient.builder()
                .baseUrl(ai.serverUrl())
                .requestFactory(factory);

        if (ai.serverToken() != null && !ai.serverToken().isBlank()) {
            builder.defaultHeader("X-Internal-Token", ai.serverToken());
        }

        this.http = builder.build();

        log.info("보고서 AI 서버 사용: {}", ai.serverUrl());
    }

    /** 테스트용 생성자 */
    ServerReportAi(RestClient http) {
        this.http = http;
    }

    @Override
    public Draft draft(long examId, Map<String, Object> summary) {

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("examId", examId);
        body.put("summary", summary);

        Reply reply;

        try {
            reply = http.post()
                    .uri("/internal/reports/draft")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(Reply.class);

        } catch (ResourceAccessException e) {

            if (hasCause(e, HttpConnectTimeoutException.class)) {
                log.warn(
                        "보고서 AI 서버 연결 시간 초과: examId={}",
                        examId
                );
                throw new IllegalStateException(
                        "보고서 AI 서버 연결 시간이 초과되었습니다."
                );
            }

            if (hasCause(e, HttpTimeoutException.class)
                    || hasCause(e, SocketTimeoutException.class)) {
                log.warn(
                        "보고서 AI 서버 응답 시간 초과: examId={}",
                        examId
                );
                throw new IllegalStateException(
                        "보고서 AI 서버 응답 시간이 초과되었습니다."
                );
            }

            log.warn(
                    "보고서 AI 서버 통신 실패: examId={}",
                    examId
            );
            throw new IllegalStateException(
                    "보고서 AI 서버와 통신하지 못했습니다."
            );

        } catch (RestClientResponseException e) {
            log.warn(
                    "보고서 AI 서버 응답 오류: examId={}, status={}",
                    examId,
                    e.getStatusCode()
            );
            throw new IllegalStateException(
                    "보고서 AI 서버가 오류를 반환했습니다."
            );

        } catch (RestClientException e) {
            log.warn(
                    "보고서 AI 서버 응답 처리 실패: examId={}, errorType={}",
                    examId,
                    e.getClass().getSimpleName()
            );
            throw new IllegalStateException(
                    "보고서 AI 서버의 응답을 처리하지 못했습니다."
            );
        }

        if (reply == null
                || reply.content == null
                || reply.content.isBlank()
                || reply.model == null
                || reply.model.isBlank()
                || reply.promptVersion == null
                || reply.promptVersion.isBlank()
                || reply.evidenceScores == null
                || reply.evidenceScores.isEmpty()) {

            throw new IllegalStateException(
                    "보고서 AI 서버의 응답이 유효하지 않습니다."
            );
        }

        Map<String, String> basis = new LinkedHashMap<>();

        for (EvidenceSection section : reply.evidenceScores) {
            if (section == null
                    || section.section == null
                    || section.section.isBlank()
                    || section.scores == null
                    || section.scores.isEmpty()) {
                throw new IllegalStateException(
                        "보고서 근거 점수의 영역 정보가 유효하지 않습니다."
                );
            }

            for (EvidenceScore score : section.scores) {
                if (score == null
                        || score.name == null
                        || score.name.isBlank()) {
                    throw new IllegalStateException(
                            "보고서 근거 점수의 이름이 유효하지 않습니다."
                    );
                }

                if (!score.valuePresent) {
                    throw new IllegalStateException(
                            "보고서 근거 점수의 값이 누락되었습니다."
                    );
                }

                if (score.value != null
                        && !(score.value instanceof String)
                        && !(score.value instanceof Number)
                        && !(score.value instanceof Boolean)) {
                    throw new IllegalStateException(
                            "보고서 근거 점수의 값이 유효하지 않습니다."
                    );
                }

                String key = section.section + " / " + score.name;
                String value = score.value == null
                        ? "null"
                        : String.valueOf(score.value);

                if (basis.containsKey(key)) {
                    throw new IllegalStateException(
                            "보고서 근거 점수가 중복되었습니다."
                    );
                }

                basis.put(key, value);
            }
        }

        return new Draft(
                reply.content,
                basis,
                reply.model,
                reply.promptVersion
        );
    }

    private static boolean hasCause(
            Throwable error,
            Class<? extends Throwable> type
    ) {
        Throwable cause = error;

        while (cause != null) {
            if (type.isInstance(cause)) {
                return true;
            }

            cause = cause.getCause();
        }

        return false;
    }

    @Override
    public String modelName() {
        return "server";
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class Reply {
        public String content;
        public List<EvidenceSection> evidenceScores;
        public String model;
        public String promptVersion;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class EvidenceSection {
        public String section;
        public List<EvidenceScore> scores;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class EvidenceScore {
        public String name;
        private Object value;
        private boolean valuePresent = false;

        @JsonSetter(value = "value", nulls = Nulls.SET)
        public void setValue(Object value) {
            this.value = value;
            this.valuePresent = true;
        }
    }
}
