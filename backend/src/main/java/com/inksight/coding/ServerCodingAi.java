package com.inksight.coding;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument.CodingAlternative;
import java.net.http.HttpClient;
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
import org.springframework.web.client.RestClientResponseException;

/**
 * Python AI 서버(ai-server/) 호출. 노션 API 명세서 "AI 서버 부호 제안 요청 (Spring → AI 서버, 내부)".
 *
 * <ul>
 *   <li>AI 서버가 안에서 다시 요청(최대 3번)하므로 Spring은 반응 하나당 한 번만 부른다.</li>
 *   <li>422·502: 그 반응만 "AI 제안 없음" ({@link NoSuggestionException})</li>
 *   <li>연결 실패·시간 초과: 분석 전체를 멈춘다 ({@link AiUnavailableException})</li>
 *   <li>503(AI 사용 한도 초과): 분석 전체를 멈추고 이유를 알린다 ({@link AiQuotaExceededException})</li>
 *   <li>서버 로그에 반응 원문을 남기지 않는다.</li>
 *   <li>v4: 표시한 영역의 형태질 표 항목(fq_table)을 함께 보낸다. AI가 항목을 고르면 형태질은 표 값이다.</li>
 *   <li>v5: 카드 방향, 평범반응 목록, 영역 판정 메모를 함께 보낸다. 목록으로 정한 P는 다시 보지 않는다.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "inksight.ai", name = "provider", havingValue = "server")
public class ServerCodingAi implements CodingAi {
    private static final Logger log = LoggerFactory.getLogger(ServerCodingAi.class);
    private static final List<String> ROMAN = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");

    private final RestClient http;

    @Autowired
    public ServerCodingAi(AppProperties props) {
        AppProperties.Ai ai = props.aiOrDefault();
        if (ai.serverUrl() == null || ai.serverUrl().isBlank()) {
            throw new IllegalStateException("inksight.ai.server-url(AI_SERVER_URL)이 비어 있습니다.");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                // http:// 에서 HTTP/2 업그레이드를 시도하면 uvicorn이 요청 본문을 받지 못한다. HTTP/1.1로 고정
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(ai.timeout()));
        RestClient.Builder builder = RestClient.builder().baseUrl(ai.serverUrl()).requestFactory(factory);
        if (ai.serverToken() != null && !ai.serverToken().isBlank()) {
            builder.defaultHeader("X-Internal-Token", ai.serverToken());
        }
        this.http = builder.build();
        log.info("AI 서버 사용: {}", ai.serverUrl());
    }

    /** 테스트용 */
    ServerCodingAi(RestClient http) {
        this.http = http;
    }

    @Override
    public Suggestion suggest(Request req) {
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("code", req.location());
        location.put("area_codes", req.areaCodes());
        location.put("space_candidate", req.spaceCandidate());
        location.put("uncertain", req.locationUncertain());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("exam_id", req.examId());
        body.put("response_no", req.responseNo());
        body.put("card_no", ROMAN.indexOf(req.card()) + 1);
        body.put("response", req.response());
        body.put("reason", req.inquiry());
        body.put("location", location);
        // 표시한 영역의 형태질 표 항목(v4). AI 서버 요청 형식의 제한(최대 500개, 이름 200자)에 맞춘다
        body.put("fq_table", req.fqTable() == null ? List.of() : req.fqTable().stream()
                .filter(e -> e.item().length() <= 200).limit(500)
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("item", e.item());
                    m.put("fq", e.fq());
                    m.put("rot", e.rot());
                    return m;
                }).toList());
        // v5: 카드 방향, 평범반응 목록, 영역 판정 메모. AI 서버 요청 형식의 제한(목록 20개, 메모 10개)에 맞춘다
        body.put("rotation", req.rotation());
        body.put("populars", req.populars() == null ? List.of() : req.populars().stream().limit(20)
                .map(p -> Map.of("description", p.description(), "contents", p.contents(),
                        "names", p.names() == null ? List.of() : p.names())).toList());
        body.put("location_notes", req.locationNotes() == null ? List.of() : req.locationNotes().stream()
                .limit(10).map(n -> n.length() > 200 ? n.substring(0, 200) : n).toList());

        Reply r;
        try {
            r = http.post().uri("/coding/suggest").contentType(MediaType.APPLICATION_JSON).body(body)
                    .retrieve().body(Reply.class);
        } catch (ResourceAccessException e) {
            throw new AiUnavailableException("AI 서버에 연결할 수 없거나 시간 제한을 넘겼습니다.", e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 503) {
                throw new AiQuotaExceededException("AI 사용 한도 초과", e);
            }
            // 응답 본문에는 원문이 없지만, 상태 코드만 남긴다
            log.warn("AI 서버 오류 {} (검사 {}, 반응 {})", e.getStatusCode().value(), req.examId(), req.responseNo());
            throw new NoSuggestionException("AI 서버 " + e.getStatusCode().value());
        }
        if (r == null) {
            throw new NoSuggestionException("AI 서버 응답이 비어 있습니다.");
        }
        return new Suggestion(r.dq, r.determinants, r.fq, r.pair, r.contents, r.popular, r.zActivity,
                r.specials == null ? List.of() : r.specials, r.space, r.evidence, r.confidence,
                r.responseMasked, r.reasonMasked, r.aiModel, r.promptVersion == null ? null : r.promptVersion.toString(), r.fqItem,
                "list".equals(r.pSource) || "table".equals(r.pSource), r.zActivities,
                r.uncertainFields == null ? List.of() : r.uncertainFields,
                r.alternatives == null ? List.of() : r.alternatives);
    }

    @Override
    public String modelName() {
        return "server";
    }

    @Override
    public String promptVersion() {
        return null;
    }

    @Override
    public int maxTries() {
        return 1;
    }

    /** AI 서버 응답 본문 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class Reply {
        public String dq;
        public List<String> determinants;
        public String fq;
        public boolean pair;
        public List<String> contents;
        public boolean popular;
        @JsonProperty("z_activity")
        public String zActivity;
        @JsonProperty("z_activities")
        public List<String> zActivities;
        @JsonProperty("uncertain_fields")
        public List<String> uncertainFields;
        public List<CodingAlternative> alternatives;
        public List<String> specials;
        public boolean space;
        public String evidence;
        public double confidence;
        @JsonProperty("response_masked")
        public String responseMasked;
        @JsonProperty("reason_masked")
        public String reasonMasked;
        @JsonProperty("ai_model")
        public String aiModel;
        @JsonProperty("prompt_version")
        public Integer promptVersion;
        @JsonProperty("fq_item")
        public String fqItem;
        @JsonProperty("p_source")
        public String pSource;
    }
}
