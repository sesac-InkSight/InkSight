package com.inksight.usage;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** AI 서버 응답의 usage 칸. 실패 응답에도 이미 쓴 토큰이 있으면 들어 있다. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class AiReplyUsage {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public String model;
    @JsonProperty("input_tokens")
    public long inputTokens;
    @JsonProperty("cached_tokens")
    public long cachedTokens;
    @JsonProperty("output_tokens")
    public long outputTokens;
    @JsonProperty("cost_usd")
    public BigDecimal costUsd;

    public static UsageMeter.Usage of(AiReplyUsage u) {
        return u == null ? null
                : new UsageMeter.Usage(u.model, u.inputTokens, u.cachedTokens, u.outputTokens, u.costUsd);
    }

    /** 실패 응답에 적힌 이미 쓴 토큰. 없거나 읽을 수 없으면 null */
    public static UsageMeter.Usage of(RestClientResponseException e) {
        try {
            JsonNode usage = JSON.readTree(e.getResponseBodyAsByteArray()).path("usage");
            return usage.isObject() ? of(JSON.treeToValue(usage, AiReplyUsage.class)) : null;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }
}
