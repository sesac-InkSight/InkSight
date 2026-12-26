package com.inksight.report;

import com.inksight.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Python Judge v5 API 호출 (#97).
 * 보고서 생성 및 DB 저장과 분리한다.
 */
@Component
public class ServerReportJudge {

    private static final Logger log = LoggerFactory.getLogger(ServerReportJudge.class);

    private final RestClient http;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public record Evaluation(
            boolean succeeded,
            JsonNode result,
            String errorCode,
            String errorMessage,
            JsonNode metadata) {}

    @Autowired
    public ServerReportJudge(AppProperties props) {
        AppProperties.Ai ai = props.aiOrDefault();

        if (ai.serverUrl() == null || ai.serverUrl().isBlank()) {
            this.http = null;
            return;
        }

        JdkClientHttpRequestFactory factory =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .connectTimeout(Duration.ofSeconds(5))
                                .build());

        factory.setReadTimeout(
                Duration.ofSeconds(Math.max(200, ai.timeout())));

        RestClient.Builder builder = RestClient.builder()
                .baseUrl(ai.serverUrl())
                .requestFactory(factory);

        if (ai.serverToken() != null
                && !ai.serverToken().isBlank()) {
            builder.defaultHeader(
                    "X-Internal-Token", ai.serverToken());
        }

        this.http = builder.build();
    }

    /** 시험용 생성자 */
    ServerReportJudge(RestClient http) {
        this.http = http;
    }

    public Evaluation evaluate(
            long examId,
            Map<String, Object> summary,
            String content,
            Map<String, String> basis,
            String reportVersion) {

        if (http == null) {
            return failure(
                    "JUDGE_SERVER_NOT_CONFIGURED",
                    "평가 AI 서버가 설정되지 않았습니다.",
                    null);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("examId", examId);
        body.put("summary", summary);
        body.put("content", content);
        body.put("basis", basis);
        body.put("reportVersion", reportVersion);

        Evaluation evaluation = call(body, reportVersion);
        if (!evaluation.succeeded()) {
            // 응답 원문에는 보고서 내용이 들어 있을 수 있어 정해 둔 코드만 남긴다
            log.warn("보고서 평가 실패: examId={}, code={}", examId, evaluation.errorCode());
        }
        return evaluation;
    }

    private Evaluation call(Map<String, Object> body, String reportVersion) {
        try {
            JsonNode result = http.post()
                    .uri("/internal/reports/judge")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            if (!validResult(result, reportVersion)) {
                return failure("INVALID_JUDGE_RESPONSE", "평가 AI 서버의 응답이 올바르지 않습니다.", null);
            }
            return new Evaluation(true, result, null, null, result.path("metadata"));

        } catch (RestClientResponseException e) {
            return parseError(e);

        } catch (ResourceAccessException e) {
            return timedOut(e)
                    ? failure("JUDGE_TIMEOUT", "평가 AI 서버의 응답 시간이 초과되었습니다.", null)
                    : failure("JUDGE_CONNECTION_FAILED", "평가 AI 서버와 통신하지 못했습니다.", null);

        } catch (RestClientException e) {
            return timedOut(e)
                    ? failure("JUDGE_TIMEOUT", "평가 AI 서버의 응답 시간이 초과되었습니다.", null)
                    : failure("JUDGE_RESPONSE_FAILED", "평가 AI 서버의 응답을 처리하지 못했습니다.", null);
        }
    }

    private static boolean timedOut(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static boolean validResult(JsonNode result, String reportVersion) {
        if (result == null || !result.isObject()) {
            return false;
        }
        JsonNode metadata = result.path("metadata");
        JsonNode scores = result.path("score_summary");
        JsonNode review = result.path("review_status");
        JsonNode issues = review.path("critical_issue_count");
        String model = text(metadata.path("judge_model"));

        return reportVersion.equals(text(metadata.path("report_version")))
                && "v5".equals(text(metadata.path("judge_prompt_version")))
                && !model.isBlank() && model.length() <= 60
                && text(metadata.path("judge_prompt_fingerprint")).matches("[0-9a-f]{12}")
                && result.path("deterministic_evaluation").isObject()
                && result.path("judge_evaluation").isObject()
                && validScore(scores.path("clinical"))
                && validScore(scores.path("writing_quality"))
                && review.path("additional_review_required").isBoolean()
                && issues.isIntegralNumber() && issues.canConvertToInt() && issues.asInt() >= 0
                && review.path("clinical_review_required").isBoolean()
                && review.path("clinical_review_required").asBoolean();
    }

    private static boolean validScore(JsonNode section) {
        JsonNode score = section.path("normalized_score");
        return score.isNull() || (score.isNumber() && score.asDouble() >= 0 && score.asDouble() <= 100);
    }

    /** 글자가 아니면(없음, 객체, 숫자 등) 빈 글자 */
    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : "";
    }

    private Evaluation parseError(RestClientResponseException error) {
        if (error.getStatusCode().value() == 401) {
            return failure("AI_SERVER_AUTH_FAILED", "평가 AI 서버 인증에 실패했습니다. 관리자에게 문의해 주세요.", null);
        }
        try {
            JsonNode root = mapper.readTree(error.getResponseBodyAsByteArray());
            String code = root == null ? "" : text(root.path("error").path("code"));
            // 서버가 보낸 문구는 쓰지 않는다. 아는 코드만 정해 둔 문구로 바꾼다
            String message = switch (code) {
                case "QUOTA_EXCEEDED" -> "AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요.";
                case "JUDGE_LLM_CALL_FAILED" -> "평가 AI를 호출하지 못했습니다.";
                case "INVALID_USAGE" -> "평가 AI의 토큰 사용량이 올바르지 않습니다.";
                case "JUDGE_OUTPUT_CHECK_FAILED" -> "평가 AI의 결과가 검증 기준에 맞지 않습니다.";
                case "INVALID_JUDGE_REQUEST" -> "평가 입력이 올바르지 않습니다.";
                case "INVALID_JUDGE_EVIDENCE" -> "저장된 근거 지표가 확정된 요약표와 일치하지 않습니다.";
                default -> null;
            };
            if (message != null) {
                JsonNode metadata = root.path("metadata");
                return failure(code, message, metadata.isObject() && !metadata.isEmpty() ? metadata : null);
            }
        } catch (tools.jackson.core.JacksonException ignored) {
            // JSON이 아닌 오류 응답. 원문은 남기지 않는다
        }
        return failure("JUDGE_SERVER_ERROR", "평가 AI 서버가 오류를 반환했습니다.", null);
    }

    private static Evaluation failure(String code, String message, JsonNode metadata) {
        return new Evaluation(false, null, code, message, metadata);
    }
}
