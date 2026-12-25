package com.inksight.report;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamState;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 검사를 한글(.hwpx)로 만든다. 파일은 AI 서버(POST /report/hwpx)가 그린다.
 * 여기서는 DocxExporter 와 같은 규칙으로 값을 글자로 풀어 보내기만 한다.
 */
@Component
public class HwpxExporter {
    private static final Logger log = LoggerFactory.getLogger(HwpxExporter.class);
    private static final String FONT = "맑은 고딕"; // 한글(한컴오피스)의 기본 고딕. 기기별로 바꾸지 않는다

    private final CardImageRenderer cards;
    private final RestClient http;

    @Autowired
    public HwpxExporter(CardImageRenderer cards, AppProperties props) {
        this.cards = cards;
        AppProperties.Ai ai = props.aiOrDefault();
        if (ai.serverUrl() == null || ai.serverUrl().isBlank()) {
            // 주소를 비웠을 때만 온다. dummy 설정에도 기본 주소가 있어, 서버를 안 켠 경우는 "연결하지 못했거나"로 안내된다
            this.http = null;
            return;
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(60));
        RestClient.Builder builder = RestClient.builder().baseUrl(ai.serverUrl()).requestFactory(factory);
        if (ai.serverToken() != null && !ai.serverToken().isBlank()) {
            builder.defaultHeader("X-Internal-Token", ai.serverToken());
        }
        this.http = builder.build();
    }

    /** 테스트용 */
    HwpxExporter(CardImageRenderer cards, RestClient http) {
        this.cards = cards;
        this.http = http;
    }

    public byte[] export(ExamDocument doc) {
        if (http == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI 서버가 설정되지 않아 한글(.hwpx) 파일을 만들 수 없습니다.");
        }
        try {
            byte[] body = http.post().uri("/report/hwpx").contentType(MediaType.APPLICATION_JSON)
                    .body(payload(doc)).retrieve().body(byte[].class);
            if (body == null || body.length == 0) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "한글(.hwpx) 파일을 만들지 못했습니다.");
            }
            return body;
        } catch (ResourceAccessException e) {
            // ConnectException 이면 서버에 닿지 못한 것, HttpTimeoutException 이면 시간 초과
            log.warn("AI 서버 HWPX 연결 실패: {}", e.getCause().getClass().getSimpleName());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AI 서버에 연결하지 못했거나 시간 제한을 넘겼습니다.");
        } catch (RestClientResponseException e) {
            log.warn("AI 서버 HWPX 오류 {}", e.getStatusCode().value());
            String why = e.getStatusCode().value() == 401
                    ? "AI 서버 인증에 실패했습니다. 백엔드와 AI 서버의 AI_SERVER_TOKEN이 같은지 확인해 주세요."
                    : "한글(.hwpx) 파일을 만들지 못했습니다.";
            throw new ApiException(HttpStatus.BAD_GATEWAY, why);
        } catch (RestClientException e) { // 응답이 오다가 끊기거나 멈춘 경우 등. 위의 두 예외보다 넓어서 맨 뒤에 둔다
            log.warn("AI 서버 HWPX 응답을 다 받지 못했습니다: {}", e.getMostSpecificCause().getClass().getSimpleName());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "한글(.hwpx) 파일을 만들지 못했습니다.");
        }
    }

    Map<String, Object> payload(ExamDocument doc) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("font", FONT);
        p.put("info", "내담자 코드: " + doc.getClientCode()
                + (doc.getClientName() == null ? "" : "    내담자: " + doc.getClientName())
                + "    검사일: " + doc.getExamDate()
                + "    진행 단계: " + doc.getState().getLabel());
        if (doc.getState() != ExamState.COMPLETE) {
            p.put("draft_note", "※ 작성 중인 결과지입니다. 확정되지 않은 내용이 있을 수 있습니다.");
        }
        boolean hasCode = doc.getResponses().stream().anyMatch(x -> !DocxExporter.codeText(x.getCoding()).isEmpty());
        p.put("has_codes", hasCode);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ExamDocument.Response r : doc.getResponses()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("no", r.getNo());
            row.put("card", r.getCard());
            byte[] png = cards.aspect(r) > 0 ? cards.render(r) : null;
            row.put("image_b64", png == null ? null : Base64.getEncoder().encodeToString(png));
            row.put("response", nz(r.getResponse()));
            row.put("inquiry", nz(r.getInquiry()));
            row.put("codes", DocxExporter.codeText(r.getCoding()));
            rows.add(row);
        }
        p.put("responses", rows);

        List<Map<String, Object>> sections = new ArrayList<>();
        if (doc.getSummary() != null) {
            for (Map.Entry<String, Object> e : ReportService.effectiveSummary(doc).entrySet()) {
                if (!(e.getValue() instanceof Map<?, ?> section) || section.isEmpty()) {
                    continue;
                }
                sections.add(section(e.getKey(), section));
            }
            String note = doc.getSummary().getNote();
            if (note != null && !note.isBlank()) {
                p.put("summary_note", "※ " + note);
            }
        }
        p.put("sections", sections);
        p.put("report", doc.getReport() == null ? "" : nz(doc.getReport().getText()));
        return p;
    }

    private static Map<String, Object> section(String key, Map<?, ?> section) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("label", DocxExporter.SUMMARY_LABELS.getOrDefault(key, key));
        if ("fq".equals(key) && section.values().iterator().next() instanceof Map<?, ?> first) {
            // 형태질: 행 = 수준, 열 = 그룹. 머리줄은 ["", 그룹...]
            List<Object> groups = new ArrayList<>(section.keySet());
            List<String> head = new ArrayList<>(List.of(""));
            groups.forEach(g -> head.add(String.valueOf(g)));
            List<List<String>> rows = new ArrayList<>();
            for (Object level : first.keySet()) {
                List<String> row = new ArrayList<>(List.of(String.valueOf(level)));
                for (Object g : groups) {
                    row.add(DocxExporter.summaryText(section.get(g) instanceof Map<?, ?> gm ? gm.get(level) : null));
                }
                rows.add(row);
            }
            s.put("pairs", false);
            s.put("head", head);
            s.put("rows", rows);
            return s;
        }
        List<String[]> pairs = "determinants".equals(key) ? DocxExporter.determinantRows(section) : DocxExporter.summaryRows(section);
        s.put("pairs", true);
        s.put("rows", pairs.stream().map(List::of).toList());
        return s;
    }

    private static String nz(String v) {
        return v == null ? "" : v;
    }
}
