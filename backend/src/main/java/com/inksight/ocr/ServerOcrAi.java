package com.inksight.ocr;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.usage.AiReplyUsage;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Python AI 서버(ai-server/)의 POST /ocr/read 호출. 사진을 읽는 모델과 API 키는 AI 서버가 가진다.
 * 사진(JPEG 바이트)을 그대로 보내고, AI 서버가 돌려준 글(JSON 초안)을 넘긴다. 형식 검사는 OcrService가 한다.
 */
@Component
@Primary
@ConditionalOnProperty(prefix = "inksight.ai", name = "ocr-provider", havingValue = "server")
public class ServerOcrAi implements OcrAi {
    private static final Logger log = LoggerFactory.getLogger(ServerOcrAi.class);

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Reply(@JsonProperty("raw_text") String rawText, String model,
                 @JsonProperty("input_tokens") Long inputTokens, @JsonProperty("output_tokens") Long outputTokens,
                 AiReplyUsage usage) {}

    private final RestClient http;

    @Autowired
    public ServerOcrAi(AppProperties props) {
        AppProperties.Ai ai = props.aiOrDefault();
        if (ai.serverUrl() == null || ai.serverUrl().isBlank()) {
            throw new IllegalStateException("inksight.ai.server-url(AI_SERVER_URL)이 비어 있습니다.");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                // http:// 에서 HTTP/2 업그레이드를 시도하면 uvicorn이 요청 본문을 받지 못한다. HTTP/1.1로 고정
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(ai.ocrTimeout()));
        RestClient.Builder builder = RestClient.builder().baseUrl(ai.serverUrl()).requestFactory(factory);
        if (ai.serverToken() != null && !ai.serverToken().isBlank()) {
            builder.defaultHeader("X-Internal-Token", ai.serverToken());
        }
        this.http = builder.build();
        log.info("OCR은 AI 서버 사용: {}", ai.serverUrl());
    }

    /** 테스트용 */
    ServerOcrAi(RestClient http) {
        this.http = http;
    }

    @Override
    public Result read(byte[] jpeg) {
        return post("/ocr/read", MediaType.IMAGE_JPEG, jpeg);
    }

    @Override
    public Result readDocument(byte[] file, String ext) {
        return post("/import/read?ext=" + ext, MediaType.APPLICATION_OCTET_STREAM, file);
    }

    private Result post(String uri, MediaType type, byte[] body) {
        Reply r;
        try {
            r = http.post().uri(uri).contentType(type).body(body).retrieve().body(Reply.class);
        } catch (ResourceAccessException e) {
            String message = "AI 서버에 연결하지 못했거나 시간 제한을 넘겼습니다.";
            throw neverConnected(e) ? new ApiException(HttpStatus.BAD_GATEWAY, OcrQuota.AI_NOT_CALLED, message)
                    : new ApiException(HttpStatus.BAD_GATEWAY, message);
        } catch (RestClientResponseException e) {
            // AI 서버가 {"message": "..."}로 사용자에게 보여 줄 이유를 준다(분량 초과, 거절, 한도 초과 등)
            log.warn("AI 서버 OCR 오류 {}", e.getStatusCode().value());
            if (e.getStatusCode().value() == 401) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, OcrQuota.AI_NOT_CALLED,
                        "AI 서버 인증에 실패했습니다. 백엔드와 AI 서버의 AI_SERVER_TOKEN이 같은지 확인해 주세요.");
            }
            if (e.getStatusCode().value() == 503) { // AI 서버는 회사의 한도·잔액이 바닥났을 때만 503을 준다
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, OcrQuota.PROVIDER_EXHAUSTED, OcrQuota.EXHAUSTED_MESSAGE);
            }
            HttpStatus status = HttpStatus.valueOf(e.getStatusCode().value() == 422 ? 422 : 502);
            // 열 수 없는 파일처럼 AI를 부르기 전에 거절한 것은 AI 서버가 ai_called=false로 알려 준다
            throw notCalled(e) ? new ApiException(status, OcrQuota.AI_NOT_CALLED, messageOf(e))
                    : new ApiException(status, messageOf(e));
        }
        if (r == null || r.rawText() == null) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AI 서버 응답이 비어 있습니다.");
        }
        return new Result(r.rawText(), r.model() == null ? "server" : r.model(),
                r.inputTokens() == null ? 0 : r.inputTokens(), r.outputTokens() == null ? 0 : r.outputTokens(),
                AiReplyUsage.of(r.usage()));
    }

    /** 연결 자체가 안 됐으면 true. 연결한 뒤의 시간 초과·끊김은 AI를 이미 불렀을 수 있어 false */
    private static boolean neverConnected(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException || t instanceof java.net.http.HttpConnectTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private static boolean notCalled(RestClientResponseException e) {
        try {
            return !JsonMapper.builder().build().readTree(e.getResponseBodyAsString()).path("ai_called").asBoolean(true);
        } catch (Exception ignored) {
            return false; // 본문이 JSON이 아니면 불렀을 수 있다고 본다
        }
    }

    private static String messageOf(RestClientResponseException e) {
        try {
            String m = JsonMapper.builder().build().readTree(e.getResponseBodyAsString()).path("message").asString("");
            if (!m.isBlank()) {
                return m;
            }
        } catch (Exception ignored) {
            // 본문이 JSON이 아니면 기본 문구
        }
        return "AI 서버가 사진을 처리하지 못했습니다.";
    }
}
