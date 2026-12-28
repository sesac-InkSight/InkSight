package com.inksight.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.entry;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spring → AI 서버(/internal/reports/draft) 보고서 초안 요청·응답 형식과 오류 처리.
 * 실제 AI 서버·유료 API는 부르지 않는다(MockRestServiceServer, 실제 클라이언트 시험은 127.0.0.1 임시 서버).
 */
class ServerReportAiTest {
    private static final String URL = "http://ai/internal/reports/draft";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MockRestServiceServer server;
    private ServerReportAi ai;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        ai = new ServerReportAi(builder.build());
    }

    private static Map<String, Object> summary() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("R", 17);
        s.put("L", 0.55);
        return s;
    }

    /** 검증을 통과하는 최소 근거(영역 1개·점수 1개) */
    private static final String VALID = """
            [{"section":"핵심 영역","scores":[{"name":"R","value":17}]}]""";

    private static final String INVALID = "보고서 AI 서버의 응답이 유효하지 않습니다.";
    private static final String BAD_SECTION = "보고서 근거 점수의 영역 정보가 유효하지 않습니다.";
    private static final String BAD_NAME = "보고서 근거 점수의 이름이 유효하지 않습니다.";
    private static final String BAD_VALUE = "보고서 근거 점수의 값이 유효하지 않습니다.";
    private static final String MISSING_VALUE = "보고서 근거 점수의 값이 누락되었습니다.";
    private static final String DUPLICATE = "보고서 근거 점수가 중복되었습니다.";
    private static final String UNPROCESSABLE = "보고서 AI 서버의 응답을 처리하지 못했습니다.";
    /** PR #31 추가 수정: 사용자에게는 관리자 문의 안내만(AI_SERVER_TOKEN 안내는 서버 로그에만) */
    private static final String AUTH_FAILED_MSG = "AI 서비스 연결에 문제가 발생했습니다. 관리자에게 문의해 주세요.";
    private static final String QUOTA_MSG = "AI 사용 한도를 초과했습니다. 관리자에게 문의해 주세요.";
    private static final String UNAVAILABLE_MSG = "현재 보고서 AI 서비스를 사용할 수 없습니다. 잠시 후 다시 시도하거나 관리자에게 문의해 주세요.";

    /** 영역 S, 지표 X 하나에 value 자리만 바꿔 넣는다 */
    private static String single(String valueJson) {
        return """
                [{"section":"S","scores":[{"name":"X","value":%s}]}]""".formatted(valueJson);
    }

    private void expectFailure(String evidence, String message) {
        respond(reply(evidence));
        assertThatThrownBy(() -> ai.draft(1, summary()))
                .isInstanceOf(ApiException.class)
                .hasMessage(message)
                .hasNoCause();
        server.verify();
    }

    private static String reply(String evidenceScores) {
        return """
                {"content":"초안 문단","model":"gpt-6.1-terra","promptVersion":"report-v4",
                 "evidenceScores":%s}""".formatted(evidenceScores);
    }

    private void respond(String json) {
        server.expect(requestTo(URL)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    // ───────────────────────── 요청 ─────────────────────────

    @Nested
    @DisplayName("요청 형식")
    class RequestFormat {

        @Test
        @DisplayName("POST /internal/reports/draft 로 JSON 본문을 보낸다")
        void postsToDraftPath() {
            server.expect(requestTo(URL))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                    .andRespond(withSuccess(reply(VALID), MediaType.APPLICATION_JSON));

            ai.draft(12, summary());

            server.verify();
        }

        @Test
        @DisplayName("본문은 examId와 summary 두 항목뿐이다")
        void bodyHasExamIdAndSummaryOnly() {
            server.expect(requestTo(URL))
                    .andExpect(content().json("""
                            {"examId":12,"summary":{"R":17,"L":0.55}}""", true))
                    .andRespond(withSuccess(reply(VALID), MediaType.APPLICATION_JSON));

            ai.draft(12, summary());

            server.verify();
        }

        @Test
        @DisplayName("지표명은 특수문자 그대로, 평평한 키로 보낸다(점·슬래시로 쪼개지 않는다)")
        void flatKeysWithSpecialCharactersArePreserved() {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("XA%", 0.8);
            s.put("X-%", 0.12);
            s.put("FC:CF+C", "2:3");
            s.put("3r+(2)/R", 0.41);
            s.put("Pure H", 2);
            s.put("a:p", "5:3");
            s.put("Afr", 0.6);
            s.put("S-%", 0.0);
            s.put("Zd", -3.5);
            s.put("2AB+(Art+Ay)", 1);
            s.put("한글 지표", "값");

            server.expect(requestTo(URL))
                    .andExpect(req -> {
                        JsonNode summary = body(req).get("summary");
                        assertThat(summary.propertyNames()).containsExactly("XA%", "X-%", "FC:CF+C", "3r+(2)/R",
                                "Pure H", "a:p", "Afr", "S-%", "Zd", "2AB+(Art+Ay)", "한글 지표");
                        assertThat(summary.get("FC:CF+C").asString()).isEqualTo("2:3");
                        assertThat(summary.get("Zd").doubleValue()).isEqualTo(-3.5);
                        assertThat(summary.get("한글 지표").asString()).isEqualTo("값");
                    })
                    .andRespond(withSuccess(reply(VALID), MediaType.APPLICATION_JSON));

            ai.draft(7, s);

            server.verify();
        }

        @Test
        @DisplayName("중첩된 맵·목록 구조와 자료형(정수·실수·문자열·boolean·null)을 바꾸지 않는다")
        void nestedStructureAndTypesArePreserved() {
            Map<String, Object> inner = new LinkedHashMap<>();
            inner.put("W", 5);
            inner.put("D", 10);
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("int", 17);
            s.put("double", 0.5);
            s.put("wholeDouble", 2.0);
            s.put("numericString", "17");
            s.put("flag", true);
            s.put("missing", null);
            s.put("location", inner);
            s.put("list", List.of(1, "a", false));

            server.expect(requestTo(URL))
                    .andExpect(req -> {
                        JsonNode root = body(req);
                        assertThat(root.get("examId").isIntegralNumber()).isTrue();
                        assertThat(root.get("examId").longValue()).isEqualTo(9L);
                        JsonNode n = root.get("summary");
                        assertThat(n.get("int").isInt()).isTrue();
                        assertThat(n.get("double").isDouble()).isTrue();
                        assertThat(n.get("wholeDouble").isDouble()).as("2.0이 정수 2로 바뀌지 않는다").isTrue();
                        assertThat(n.get("numericString").isString()).as("문자열 \"17\"이 숫자로 바뀌지 않는다").isTrue();
                        assertThat(n.get("flag").isBoolean()).isTrue();
                        assertThat(n.has("missing")).as("null 값도 키를 빼지 않는다").isTrue();
                        assertThat(n.get("missing").isNull()).isTrue();
                        assertThat(n.get("location").isObject()).isTrue();
                        assertThat(n.get("location").get("D").intValue()).isEqualTo(10);
                        assertThat(n.get("list").isArray()).isTrue();
                        assertThat(n.get("list").get(0).isInt()).isTrue();
                        assertThat(n.get("list").get(1).isString()).isTrue();
                        assertThat(n.get("list").get(2).isBoolean()).isTrue();
                    })
                    .andRespond(withSuccess(reply(VALID), MediaType.APPLICATION_JSON));

            ai.draft(9, s);

            server.verify();
        }

        @Test
        @DisplayName("요청을 보내도 호출한 쪽의 요약표 맵은 바뀌지 않는다")
        void callerSummaryIsNotModified() {
            Map<String, Object> s = summary();
            Map<String, Object> before = new LinkedHashMap<>(s);
            respond(reply(VALID));

            ai.draft(12, s);

            assertThat(s).containsExactlyEntriesOf(before);
        }

        private JsonNode body(org.springframework.http.client.ClientHttpRequest req) {
            return JSON.readTree(((MockClientHttpRequest) req).getBodyAsString(StandardCharsets.UTF_8));
        }
    }

    // ───────────────────────── 정상 응답 ─────────────────────────

    @Nested
    @DisplayName("정상 응답 변환")
    class SuccessReply {

        @Test
        @DisplayName("보고서 내용·모델명·프롬프트 버전·근거 점수를 Draft로 옮긴다")
        void mapsReplyToDraft() {
            respond("""
                    {"content":"전체 반응 수가 적어 해석에 조심이 필요합니다.\\n두 번째 문단",
                     "model":"gpt-6.1-terra","promptVersion":"report-v4",
                     "evidenceScores":[
                       {"section":"핵심 영역","scores":[{"name":"R","value":17},{"name":"L","value":0.55}]},
                       {"section":"정보 처리","scores":[{"name":"XA%","value":0.8}]}],
                     "unknownField":"무시된다"}""");

            ReportAi.Draft d = ai.draft(12, summary());

            assertThat(d.text()).isEqualTo("전체 반응 수가 적어 해석에 조심이 필요합니다.\n두 번째 문단");
            assertThat(d.model()).isEqualTo("gpt-6.1-terra");
            assertThat(d.promptVersion()).isEqualTo("report-v4");
            assertThat(d.basis()).containsExactly(
                    entry("핵심 영역 / R", "17"),
                    entry("핵심 영역 / L", "0.55"),
                    entry("정보 처리 / XA%", "0.8"));
            server.verify();
        }

        @Test
        @DisplayName("근거 키는 '영역명 / 지표명'이고 특수문자가 든 지표명도 그대로 둔다")
        void evidenceKeyKeepsSpecialCharacters() {
            respond(reply("""
                    [{"section":"정서","scores":[{"name":"FC:CF+C","value":"2:3"},{"name":"S-%","value":0.1}]},
                     {"section":"자기 지각","scores":[{"name":"3r+(2)/R","value":0.41}]}]"""));

            ReportAi.Draft d = ai.draft(12, summary());

            assertThat(d.basis()).containsOnlyKeys("정서 / FC:CF+C", "정서 / S-%", "자기 지각 / 3r+(2)/R");
            assertThat(d.basis().get("정서 / FC:CF+C")).isEqualTo("2:3");
        }

        @Test
        @DisplayName("AI 서버가 준 모델명을 쓴다(modelName()의 고정값 server가 아니다)")
        void usesModelFromReplyNotFixedName() {
            respond(reply(VALID).replace("gpt-6.1-terra", "claude-sonnet-5-5"));

            assertThat(ai.draft(1, summary()).model()).isEqualTo("claude-sonnet-5-5");
            assertThat(ai.modelName()).isEqualTo("server");
        }
    }

    // ───────────────────────── 근거 점수 자료형 ─────────────────────────

    @Nested
    @DisplayName("근거 점수 자료형 — String·Number·Boolean·null만 받는다")
    class EvidenceValueTypes {

        @ParameterizedTest(name = "[{index}] value={0} → \"{1}\"")
        @CsvSource(delimiter = '|', textBlock = """
                17                    | 17
                12345678901           | 12345678901
                123456789012345678901 | 123456789012345678901
                0.55                  | 0.55
                2.0                   | 2.0
                1e20                  | 1.0E20
                -3                    | -3
                -3.5                  | -3.5
                0                     | 0
                0.0                   | 0.0
                -0.0                  | -0.0
                "2:3"                 | 2:3
                "보통"                 | 보통
                ""                    | ''
                "17"                  | 17
                "0.55"                | 0.55
                "-3.5"                | -3.5
                "3:2"                 | 3:2
                "N/A"                 | N/A
                "+1"                  | +1
                "-"                   | -
                "null"                | null
                true                  | true
                false                 | false
                null                  | null
                """)
        @DisplayName("정상 스칼라 값은 받아들이고 기존처럼 String.valueOf 문자열로 저장한다")
        void scalarValuesAccepted(String valueJson, String expected) {
            respond(reply(single(valueJson)));

            ReportAi.Draft d = ai.draft(1, summary());

            assertThat(d.basis()).containsExactly(entry("S / X", expected));
            server.verify();
        }

        @Test
        @DisplayName("한 응답에 여러 자료형이 섞여 있어도 순서·문자열 변환이 그대로 유지된다")
        void mixedScalarValuesKeepOrderAndConversion() {
            respond(reply("""
                    [{"section":"S","scores":[
                      {"name":"int","value":17},
                      {"name":"double","value":0.55},
                      {"name":"negative","value":-3.5},
                      {"name":"zero","value":0},
                      {"name":"string","value":"2:3"},
                      {"name":"numericString","value":"17"},
                      {"name":"true","value":true},
                      {"name":"false","value":false},
                      {"name":"null","value":null}]}]"""));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(
                    entry("S / int", "17"),
                    entry("S / double", "0.55"),
                    entry("S / negative", "-3.5"),
                    entry("S / zero", "0"),
                    entry("S / string", "2:3"),
                    entry("S / numericString", "17"),
                    entry("S / true", "true"),
                    entry("S / false", "false"),
                    entry("S / null", "null"));
        }

        @Test
        @DisplayName("[특성화] 최종 저장은 문자열이라 JSON null과 문자열 \"null\", 숫자 17과 문자열 \"17\"은 저장 후 구분되지 않는다")
        void storedStringsDoNotKeepJsonType() {
            respond(reply("""
                    [{"section":"S","scores":[
                      {"name":"jsonNull","value":null},{"name":"stringNull","value":"null"},
                      {"name":"number","value":17},{"name":"numericString","value":"17"}]}]"""));

            Map<String, String> b = ai.draft(1, summary()).basis();

            assertThat(b.get("S / jsonNull")).isEqualTo(b.get("S / stringNull")).isEqualTo("null");
            assertThat(b.get("S / number")).isEqualTo(b.get("S / numericString")).isEqualTo("17");
        }

        @ParameterizedTest(name = "[{index}] value={0}")
        @ValueSource(strings = {
                "[]",
                "[1,2]",
                "[\"2:3\"]",
                "[null]",
                "{}",
                "{\"a\":1}",
                "[[1],[2]]",
                "[{\"a\":1}]",
                "{\"a\":[1,2]}",
                "{\"a\":{\"b\":1}}",
                "[[]]",
                "{\"a\":{}}"
        })
        @DisplayName("배열·빈 배열·객체·빈 객체·중첩 배열/객체는 거부한다")
        void containerValuesRejected(String valueJson) {
            expectFailure(single(valueJson), BAD_VALUE);
        }

        @Test
        @DisplayName("앞 근거가 정상이어도 뒤에 배열·객체 값이 있으면 일부 근거만 담은 Draft를 돌려주지 않는다")
        void invalidValueAfterValidOnesStopsWholeDraft() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"L","value":0.5}]},
                     {"section":"B","scores":[{"name":"X","value":{"nested":[1]}}]}]""", BAD_VALUE);
        }
    }

    // ───────────────────────── 빈 근거 ─────────────────────────

    @Nested
    @DisplayName("빈 근거 배열")
    class EmptyEvidence {

        @Test
        @DisplayName("evidenceScores가 빈 배열이면 거부한다")
        void emptyEvidenceArrayRejected() {
            expectFailure("[]", INVALID);
        }

        @Test
        @DisplayName("영역의 scores가 빈 배열이면 거부한다")
        void emptyScoresRejected() {
            expectFailure("[{\"section\":\"빈 영역\",\"scores\":[]}]", BAD_SECTION);
        }

        @ParameterizedTest(name = "빈 영역 위치: {0}")
        @ValueSource(strings = {"first", "middle", "last"})
        @DisplayName("여러 영역 중 하나라도 scores가 비어 있으면 Draft 전체를 돌려주지 않는다")
        void oneEmptySectionAmongManyRejected(String position) {
            String a = "{\"section\":\"A\",\"scores\":[{\"name\":\"R\",\"value\":17}]}";
            String b = "{\"section\":\"B\",\"scores\":[{\"name\":\"L\",\"value\":0.5}]}";
            String empty = "{\"section\":\"빈 영역\",\"scores\":[]}";
            String evidence = switch (position) {
                case "first" -> "[" + empty + "," + a + "," + b + "]";
                case "middle" -> "[" + a + "," + empty + "," + b + "]";
                default -> "[" + a + "," + b + "," + empty + "]";
            };

            expectFailure(evidence, BAD_SECTION);
        }

        @Test
        @DisplayName("정상적인 여러 영역·점수 배열은 그대로 받아들인다")
        void normalSectionsAccepted() {
            respond(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"L","value":0.5}]},
                     {"section":"B","scores":[{"name":"XA%","value":0.8}]}]"""));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(
                    entry("A / R", "17"), entry("A / L", "0.5"), entry("B / XA%", "0.8"));
        }

        @Test
        @DisplayName("영역 1개·점수 1개인 최소 근거도 받아들인다")
        void minimalEvidenceAccepted() {
            respond(reply(VALID));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("핵심 영역 / R", "17"));
        }
    }

    // ───────────────────────── 중복 근거 ─────────────────────────

    @Nested
    @DisplayName("중복 근거 점수")
    class DuplicateEvidence {

        @Test
        @DisplayName("같은 영역·지표에 다른 값이 들어오면 거부한다")
        void sameKeyDifferentValueRejected() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"R","value":20}]}]""", DUPLICATE);
        }

        @Test
        @DisplayName("같은 영역·지표에 같은 값이 들어와도 거부한다")
        void sameKeySameValueRejected() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"R","value":17}]}]""", DUPLICATE);
        }

        @Test
        @DisplayName("같은 영역·지표에 null이 두 번 들어와도 거부한다")
        void sameKeyBothNullRejected() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":null},{"name":"R","value":null}]}]""", DUPLICATE);
        }

        @Test
        @DisplayName("서로 다른 영역에서 같은 지표명을 쓰는 것은 허용한다")
        void sameNameInDifferentSectionsAccepted() {
            respond(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17}]},
                     {"section":"B","scores":[{"name":"R","value":17}]}]"""));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("A / R", "17"), entry("B / R", "17"));
        }

        @Test
        @DisplayName("영역 객체가 따로 있어도 영역명·지표명이 같으면 중복으로 거부한다")
        void sameKeyAcrossSeparateSectionObjectsRejected() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"L","value":0.5}]},
                     {"section":"B","scores":[{"name":"X","value":1}]},
                     {"section":"A","scores":[{"name":"R","value":20}]}]""", DUPLICATE);
        }

        @Test
        @DisplayName("영역명이 같은 영역 객체가 여러 개여도 지표명이 다르면 모두 받아들인다")
        void sameSectionNameDifferentMetricsAccepted() {
            respond(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17}]},
                     {"section":"A","scores":[{"name":"L","value":0.5}]}]"""));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("A / R", "17"), entry("A / L", "0.5"));
        }

        @Test
        @DisplayName("[특성화] 대소문자가 다른 지표명은 다른 키로 본다")
        void caseSensitiveNamesAreDifferentKeys() {
            respond(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"r","value":3}]}]"""));

            assertThat(ai.draft(1, summary()).basis()).containsOnlyKeys("A / R", "A / r");
        }

        @Test
        @DisplayName("[특성화] 영역명·지표명에 ' / '가 들어 있어 합친 키가 같아지면 중복으로 거부한다")
        void joinedKeyCollisionRejected() {
            expectFailure("""
                    [{"section":"A / B","scores":[{"name":"C","value":1}]},
                     {"section":"A","scores":[{"name":"B / C","value":2}]}]""", DUPLICATE);
        }

        @Test
        @DisplayName("중복이 뒤쪽에서 나와도 앞쪽 근거만 담은 Draft를 돌려주지 않는다")
        void duplicateDoesNotReturnPartialDraft() {
            respond(reply("""
                    [{"section":"A","scores":[{"name":"R","value":17}]},
                     {"section":"B","scores":[{"name":"L","value":0.5},{"name":"L","value":0.5}]}]"""));

            ReportAi.Draft[] result = new ReportAi.Draft[1];
            assertThatThrownBy(() -> result[0] = ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage(DUPLICATE);
            assertThat(result[0]).isNull();
        }
    }

    // ───────────────────────── value 누락과 null ─────────────────────────

    @Nested
    @DisplayName("value 누락과 명시적 null 구분")
    class ValuePresence {

        @Test
        @DisplayName("value에 정상 값이 있으면 받아들인다")
        void presentValueAccepted() {
            respond(reply(single("0.55")));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("S / X", "0.55"));
        }

        @Test
        @DisplayName("value가 명시적 null이면 받아들이고 \"null\"로 저장한다")
        void explicitNullAccepted() {
            respond(reply(single("null")));

            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("S / X", "null"));
        }

        @Test
        @DisplayName("value 항목 자체가 없으면 거부한다")
        void missingValueRejected() {
            expectFailure("[{\"section\":\"S\",\"scores\":[{\"name\":\"X\"}]}]", MISSING_VALUE);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = {
                "{\"name\":\"X\",\"Value\":1}",
                "{\"name\":\"X\",\"val\":1}",
                "{\"name\":\"X\",\"values\":[1]}",
                "{\"name\":\"X\",\"score\":null}"
        })
        @DisplayName("비슷한 이름의 다른 항목만 있고 value가 없으면 누락으로 거부한다")
        void lookalikeKeysDoNotCountAsValue(String score) {
            expectFailure("[{\"section\":\"S\",\"scores\":[" + score + "]}]", MISSING_VALUE);
        }

        @Test
        @DisplayName("null 값과 누락이 섞여 있으면 누락 때문에 Draft 전체를 거부한다")
        void missingAmongNullAndValuesRejected() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17},{"name":"L","value":null}]},
                     {"section":"B","scores":[{"name":"X"}]}]""", MISSING_VALUE);
        }

        @Test
        @DisplayName("응답마다 새 객체를 만들므로 앞 응답의 value 존재 여부가 다음 응답에 남지 않는다")
        void presenceDoesNotLeakBetweenReplies() {
            respond(reply(single("null")));
            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("S / X", "null"));

            server.reset();
            expectFailure("[{\"section\":\"S\",\"scores\":[{\"name\":\"X\"}]}]", MISSING_VALUE);
        }
    }

    // ───────────────────────── 잘못된 응답 ─────────────────────────

    @Nested
    @DisplayName("잘못된 응답")
    class InvalidReply {

        private Map<String, Object> validReply() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("content", "초안");
            m.put("model", "gpt-6.1-terra");
            m.put("promptVersion", "report-v4");
            m.put("evidenceScores", List.of(Map.of("section", "A",
                    "scores", List.of(Map.of("name", "R", "value", 17)))));
            return m;
        }

        @Test
        @DisplayName("기준 응답(validReply)은 그 자체로 통과한다 — 아래 누락·null 시험이 다른 이유로 실패하지 않게")
        void baselineReplyIsValid() {
            respond(JSON.writeValueAsString(validReply()));
            assertThat(ai.draft(1, summary()).basis()).containsExactly(entry("A / R", "17"));
        }

        @Test
        @DisplayName("200 빈 본문")
        void emptyBody() {
            server.expect(requestTo(URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }

        @Test
        @DisplayName("204 No Content")
        void noContent() {
            server.expect(requestTo(URL)).andRespond(withNoContent());
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }

        @Test
        @DisplayName("빈 JSON 객체 {}")
        void emptyObject() {
            respond("{}");
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }

        @ParameterizedTest(name = "{0} 누락")
        @ValueSource(strings = {"content", "model", "promptVersion", "evidenceScores"})
        @DisplayName("필수 항목 누락")
        void missingRequiredField(String field) {
            Map<String, Object> m = validReply();
            m.remove(field);
            respond(JSON.writeValueAsString(m));

            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }

        @ParameterizedTest(name = "{0} = null")
        @ValueSource(strings = {"content", "model", "promptVersion", "evidenceScores"})
        @DisplayName("필수 항목이 null")
        void nullRequiredField(String field) {
            Map<String, Object> m = validReply();
            m.put(field, null);
            respond(JSON.writeValueAsString(m));

            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }

        @ParameterizedTest(name = "{0} 공백")
        @ValueSource(strings = {"content", "model", "promptVersion"})
        @DisplayName("문자열 필수 항목이 공백뿐")
        void blankRequiredString(String field) {
            Map<String, Object> m = validReply();
            m.put(field, "  \n ");
            respond(JSON.writeValueAsString(m));

            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class).hasMessage(INVALID);
        }
    }

    // ───────────────────────── JSON 응답 처리 예외 ─────────────────────────

    @Nested
    @DisplayName("JSON 응답 처리 예외 → IllegalStateException(\"" + "보고서 AI 서버의 응답을 처리하지 못했습니다." + "\")")
    class UnprocessableReply {
        private static final String SECRET = "SECRET-내담자-C001-R17";

        private Logger logger;
        private ListAppender<ILoggingEvent> logs;

        @BeforeEach
        void attachLogs() {
            logger = (Logger) LoggerFactory.getLogger(ServerReportAi.class);
            logs = new ListAppender<>();
            logs.start();
            logger.addAppender(logs);
        }

        @AfterEach
        void detachLogs() {
            logger.detachAppender(logs);
        }

        private void expectUnprocessable(int examId) {
            Throwable e = catchThrowable(() -> ai.draft(examId, summary()));
            assertThat(e).isInstanceOf(ApiException.class)
                    .hasMessage(UNPROCESSABLE)
                    .hasNoCause();
            assertThat(e.getSuppressed()).isEmpty();
        }

        /** 원인 사슬 전체의 문자열(예외 종류·메시지) */
        private static String chainText(Throwable e) {
            StringBuilder sb = new StringBuilder();
            for (Throwable t = e; t != null; t = t.getCause()) {
                sb.append(t).append('\n');
            }
            return sb.toString();
        }

        private List<String> warnMessages() {
            return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = {
                "{\"content\":\"초안\",",
                "{not json",
                "{\"content\":\"초안\" \"model\":\"m\"}",
                "[",
                "{\"content\":\"초안\",\"evidenceScores\":[{\"section\":\"A\",\"scores\":[{\"name\":\"R\",\"value\":17}]}"
        })
        @DisplayName("HTTP 200이지만 JSON 문법이 잘못된 경우")
        void malformedJson(String body) {
            respond(body);
            expectUnprocessable(1);
            server.verify();
        }

        @Test
        @DisplayName("JSON이 아닌 응답: text/html 200")
        void htmlResponse() {
            server.expect(requestTo(URL)).andRespond(withSuccess("<html>gateway</html>", MediaType.TEXT_HTML));
            expectUnprocessable(1);
        }

        @Test
        @DisplayName("JSON이 아닌 응답: text/plain 200")
        void plainTextResponse() {
            server.expect(requestTo(URL)).andRespond(withSuccess("OK", MediaType.TEXT_PLAIN));
            expectUnprocessable(1);
        }

        @Test
        @DisplayName("JSON이 아닌 본문을 application/json으로 보낸 경우")
        void nonJsonBodyWithJsonContentType() {
            respond("<html>gateway</html>");
            expectUnprocessable(1);
        }

        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = {
                "[1,2,3]",
                "{\"content\":\"초안\",\"model\":\"m\",\"promptVersion\":\"v\",\"evidenceScores\":{\"section\":\"A\"}}",
                "{\"content\":\"초안\",\"model\":\"m\",\"promptVersion\":\"v\",\"evidenceScores\":\"A\"}",
                "{\"content\":\"초안\",\"model\":\"m\",\"promptVersion\":\"v\",\"evidenceScores\":[{\"section\":\"A\",\"scores\":\"R\"}]}",
                "{\"content\":{\"text\":\"초안\"},\"model\":\"m\",\"promptVersion\":\"v\",\"evidenceScores\":[]}",
                "{\"content\":\"초안\",\"model\":[\"m\"],\"promptVersion\":\"v\",\"evidenceScores\":[]}"
        })
        @DisplayName("Reply 객체로 역직렬화할 수 없는 구조")
        void structureMismatch(String body) {
            respond(body);
            expectUnprocessable(1);
        }

        @Test
        @DisplayName("RestClientException이 직접 나와도 IllegalStateException으로 바꾸고 원인을 붙이지 않는다")
        void restClientExceptionIsConverted() {
            RestClient failing = RestClient.builder().baseUrl("http://ai")
                    .requestInterceptor((req, body, exec) -> {
                        throw new RestClientException("summary={R=17, 메모=" + SECRET + "}",
                                new IllegalArgumentException("cause " + SECRET));
                    })
                    .build();
            ai = new ServerReportAi(failing);

            Throwable e = catchThrowable(() -> ai.draft(77, summary()));

            assertThat(e).isInstanceOf(ApiException.class)
                    .isNotInstanceOf(RestClientException.class)
                    .hasMessage(UNPROCESSABLE)
                    .hasNoCause();
            assertThat(chainText(e)).doesNotContain(SECRET).doesNotContain("R=17");
            assertThat(warnMessages()).hasSize(1).allSatisfy(m -> assertThat(m)
                    .contains("examId=77", "errorType=RestClientException")
                    .doesNotContain(SECRET)
                    .doesNotContain("summary"));
            assertThat(logs.list).allSatisfy(ev -> {
                assertThat(ev.getLevel()).isEqualTo(Level.WARN);
                assertThat(ev.getThrowableProxy()).as("스택 추적(원래 예외 메시지)을 로그에 남기지 않는다").isNull();
            });
        }

        @Test
        @DisplayName("파싱 오류 메시지에 담긴 응답 본문(검사 데이터)이 새 예외·로그로 새지 않는다")
        void parseErrorDetailsAreNotExposed() {
            String body = "{\"content\":\"초안\",\"evidenceScores\":" + SECRET + "}";

            // 전제: 원래 RestClientException의 원인 사슬에는 본문 조각이 들어 있다
            RestClient.Builder rawBuilder = RestClient.builder().baseUrl("http://ai");
            MockRestServiceServer rawServer = MockRestServiceServer.bindTo(rawBuilder).build();
            rawServer.expect(requestTo(URL)).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
            Throwable raw = catchThrowable(() -> rawBuilder.build().post().uri("/internal/reports/draft")
                    .retrieve().body(ServerReportAi.Reply.class));
            assertThat(raw).isInstanceOf(RestClientException.class);
            assertThat(chainText(raw)).contains("SECRET");

            respond(body);
            Throwable e = catchThrowable(() -> ai.draft(5, summary()));

            assertThat(e).isInstanceOf(ApiException.class).hasMessage(UNPROCESSABLE).hasNoCause();
            assertThat(chainText(e)).doesNotContain("SECRET");
            assertThat(warnMessages()).hasSize(1).allSatisfy(m -> assertThat(m)
                    .startsWith("보고서 AI 서버 응답 처리 실패")
                    .contains("examId=5")
                    .doesNotContain("SECRET"));
            assertThat(logs.list).allSatisfy(ev -> assertThat(ev.getThrowableProxy()).isNull());
        }

        @Test
        @DisplayName("요청에 담긴 요약표 값도 오류 로그에 남기지 않는다")
        void summaryValuesAreNotLogged() {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("메모", SECRET);
            respond("{broken");

            assertThatThrownBy(() -> ai.draft(3, s)).hasMessage(UNPROCESSABLE);
            assertThat(warnMessages()).hasSize(1).allSatisfy(m -> assertThat(m).doesNotContain(SECRET));
        }

        @Test
        @DisplayName("HTTP 오류 응답은 여전히 '오류를 반환했습니다'로, 처리 실패와 섞이지 않는다")
        void httpErrorStillHandledSeparately() {
            server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                    .contentType(MediaType.APPLICATION_JSON).body("{\"detail\":\"" + SECRET + "\"}"));

            Throwable e = catchThrowable(() -> ai.draft(9, summary()));

            assertThat(e).isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버가 오류를 반환했습니다.").hasNoCause();
            assertThat(warnMessages()).hasSize(1).allSatisfy(m -> assertThat(m)
                    .startsWith("보고서 AI 서버 응답 오류")
                    .contains("status=500")
                    .doesNotContain(SECRET));
        }

        @Test
        @DisplayName("연결 실패는 여전히 '통신하지 못했습니다'로, 처리 실패와 섞이지 않는다")
        void connectionFailureStillHandledSeparately() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new ConnectException("Connection refused " + SECRET);
            });

            Throwable e = catchThrowable(() -> ai.draft(9, summary()));

            assertThat(e).hasMessage("보고서 AI 서버와 통신하지 못했습니다.");
            assertThat(chainText(e)).doesNotContain(SECRET);
            assertThat(warnMessages()).hasSize(1).allSatisfy(m -> assertThat(m)
                    .startsWith("보고서 AI 서버 통신 실패").doesNotContain(SECRET));
        }
    }

    @Nested
    @DisplayName("잘못된 근거 영역명·지표명")
    class InvalidEvidence {

        @Test
        void sectionElementNull() {
            expectFailure("[null]", BAD_SECTION);
        }

        @Test
        void sectionNameMissing() {
            expectFailure("[{\"scores\":[{\"name\":\"R\",\"value\":1}]}]", BAD_SECTION);
        }

        @Test
        void sectionNameBlank() {
            expectFailure("[{\"section\":\"  \",\"scores\":[{\"name\":\"R\",\"value\":1}]}]", BAD_SECTION);
        }

        @Test
        void sectionScoresMissing() {
            expectFailure("[{\"section\":\"A\"}]", BAD_SECTION);
        }

        @Test
        void sectionScoresNull() {
            expectFailure("[{\"section\":\"A\",\"scores\":null}]", BAD_SECTION);
        }

        @Test
        void scoreElementNull() {
            expectFailure("[{\"section\":\"A\",\"scores\":[null]}]", BAD_NAME);
        }

        @Test
        void scoreNameMissing() {
            expectFailure("[{\"section\":\"A\",\"scores\":[{\"value\":1}]}]", BAD_NAME);
        }

        @Test
        void scoreNameBlank() {
            expectFailure("[{\"section\":\"A\",\"scores\":[{\"name\":\"\",\"value\":1}]}]", BAD_NAME);
        }

        @Test
        @DisplayName("앞 항목이 정상이어도 뒤에 잘못된 항목이 있으면 일부 근거만 담은 Draft를 돌려주지 않는다")
        void partialEvidenceIsNotReturned() {
            expectFailure("""
                    [{"section":"A","scores":[{"name":"R","value":17}]},
                     {"section":"B","scores":[{"name":" ","value":1}]}]""", BAD_NAME);
        }
    }

    // ───────────────────────── HTTP 오류·통신 실패(모의) ─────────────────────────

    @Nested
    @DisplayName("HTTP 오류와 통신 실패(모의 예외)")
    class Failures {

        @ParameterizedTest(name = "HTTP {0}")
        @ValueSource(ints = {400, 401, 404, 422, 429, 500, 502, 503, 504})
        void httpErrorStatus(int status) {
            server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.valueOf(status))
                    .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"AI 서버 내부 사정\"}"));

            // PR #31: 401 → 503(AI_SERVER_AUTH_FAILED, 관리자 문의 안내), 429·503 → 503(사용 불가 안내), 그 밖 → 502
            String msg = switch (status) {
                case 401 -> AUTH_FAILED_MSG;
                case 429, 503 -> UNAVAILABLE_MSG;
                default -> "보고서 AI 서버가 오류를 반환했습니다.";
            };
            HttpStatus expected = (status == 401 || status == 429 || status == 503)
                    ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            String expectedCode = status == 401 ? "AI_SERVER_AUTH_FAILED" : null;  // 본문에 QUOTA_EXCEEDED 없음
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage(msg)
                    .hasNoCause()
                    .satisfies(x -> assertThat(((ApiException) x).getStatus()).isEqualTo(expected))
                    .satisfies(x -> assertThat(((ApiException) x).getCode()).isEqualTo(expectedCode));
        }

        @Test
        @DisplayName("연결 거부")
        void connectionRefused() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new ConnectException("Connection refused");
            });
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버와 통신하지 못했습니다.");
        }

        @Test
        @DisplayName("연결 시간 초과(HttpConnectTimeoutException)")
        void connectTimeout() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new HttpConnectTimeoutException("HTTP connect timed out");
            });
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버 연결 시간이 초과되었습니다.");
        }

        @Test
        @DisplayName("응답 시간 초과(HttpTimeoutException)")
        void responseTimeout() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new HttpTimeoutException("request timed out");
            });
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버 응답 시간이 초과되었습니다.");
        }

        @Test
        @DisplayName("응답 시간 초과(SocketTimeoutException)")
        void socketTimeout() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new SocketTimeoutException("Read timed out");
            });
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버 응답 시간이 초과되었습니다.");
        }

        @Test
        @DisplayName("원인 사슬 깊숙이 들어 있는 시간 초과도 찾아낸다")
        void nestedTimeoutCause() {
            server.expect(requestTo(URL)).andRespond(req -> {
                throw new IOException("wrapped", new HttpTimeoutException("request timed out"));
            });
            assertThatThrownBy(() -> ai.draft(1, summary()))
                    .hasMessage("보고서 AI 서버 응답 시간이 초과되었습니다.");
        }
    }

    // ───────────────────────── 실제 HTTP 클라이언트 설정 ─────────────────────────

    @Nested
    @DisplayName("실제 HTTP 클라이언트(운영 생성자) 설정")
    class RealClient {

        private ServerReportAi realClient(String url, Integer timeoutSeconds) {
            AppProperties.Ai cfg = new AppProperties.Ai("server", url, timeoutSeconds, null, null, null, null, null);
            return new ServerReportAi(new AppProperties(null, null, null, null, cfg), null);
        }

        @Test
        @DisplayName("연결 시간 제한 5초, 응답 시간 제한은 inksight.ai.timeout-seconds")
        void timeoutsAreConfigured() {
            ServerReportAi real = realClient("http://127.0.0.1:1", 37);

            RestClient http = (RestClient) ReflectionTestUtils.getField(real, "http");
            Object factory = ReflectionTestUtils.getField(http, "clientRequestFactory");
            assertThat(factory).isInstanceOf(JdkClientHttpRequestFactory.class);
            HttpClient client = (HttpClient) ReflectionTestUtils.getField(factory, "httpClient");

            assertThat(client.connectTimeout()).contains(Duration.ofSeconds(5));
            assertThat(client.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
            assertThat(ReflectionTestUtils.getField(factory, "readTimeout")).isEqualTo(Duration.ofSeconds(37));
        }

        @Test
        @DisplayName("timeout-seconds가 없으면 응답 시간 제한은 기본 200초(부호 AI와 같은 설정을 함께 쓴다)")
        void defaultReadTimeout() {
            ServerReportAi real = realClient("http://127.0.0.1:1", null);

            RestClient http = (RestClient) ReflectionTestUtils.getField(real, "http");
            Object factory = ReflectionTestUtils.getField(http, "clientRequestFactory");
            assertThat(ReflectionTestUtils.getField(factory, "readTimeout")).isEqualTo(Duration.ofSeconds(200));
        }

        @Test
        @DisplayName("server-url이 비어 있으면 시작할 때 막는다")
        void blankServerUrlRejected() {
            assertThatThrownBy(() -> realClient(" ", 10)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> realClient(null, 10)).isInstanceOf(IllegalStateException.class);
        }

        @Test
        @DisplayName("실제 연결 실패: 닫힌 로컬 포트")
        void realConnectionRefused() throws IOException {
            int port;
            try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                port = s.getLocalPort();
            }
            ServerReportAi real = realClient("http://127.0.0.1:" + port, 5);

            assertThatThrownBy(() -> real.draft(1, summary()))
                    .isInstanceOf(ApiException.class)
                    .hasMessage("보고서 AI 서버와 통신하지 못했습니다.");
        }

        @Test
        @DisplayName("실제 응답 시간 초과: 로컬 서버가 응답 시간 제한(1초)보다 늦게 답한다")
        void realReadTimeout() throws IOException {
            CountDownLatch release = new CountDownLatch(1);
            HttpServer local = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            local.createContext("/internal/reports/draft", ex -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                    byte[] b = reply(VALID).getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, b.length);
                    try (OutputStream o = ex.getResponseBody()) {
                        o.write(b);
                    }
                } catch (InterruptedException | IOException ignored) {
                    // 클라이언트가 먼저 끊는다
                } finally {
                    ex.close();
                }
            });
            local.start();
            try {
                ServerReportAi real = realClient("http://127.0.0.1:" + local.getAddress().getPort(), 1);
                long start = System.nanoTime();

                assertThatThrownBy(() -> real.draft(1, summary()))
                        .isInstanceOf(ApiException.class)
                        .hasMessage("보고서 AI 서버 응답 시간이 초과되었습니다.");
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
            } finally {
                release.countDown();
                local.stop(0);
            }
        }

        @Test
        @DisplayName("실제 클라이언트로 정상 응답을 받아 Draft로 바꾼다(로컬 서버)")
        void realRoundTrip() throws IOException {
            HttpServer local = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            String[] received = new String[1];
            local.createContext("/internal/reports/draft", ex -> {
                received[0] = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] b = reply("[{\"section\":\"A\",\"scores\":[{\"name\":\"X-%\",\"value\":0.2}]}]")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream o = ex.getResponseBody()) {
                    o.write(b);
                }
            });
            local.start();
            try {
                ServerReportAi real = realClient("http://127.0.0.1:" + local.getAddress().getPort(), 5);

                ReportAi.Draft d = real.draft(3, summary());

                assertThat(d.text()).isEqualTo("초안 문단");
                assertThat(d.basis()).containsExactly(entry("A / X-%", "0.2"));
                JsonNode sent = JSON.readTree(received[0]);
                assertThat(sent.get("examId").longValue()).isEqualTo(3L);
                assertThat(sent.get("summary").get("L").doubleValue()).isEqualTo(0.55);
            } finally {
                local.stop(0);
            }
        }
    }

    // ───────────────────────── PR #31 추가 수정: 인증 실패·사용 한도 초과 오류 코드 ─────────────────────────

    @Nested
    @DisplayName("PR #31 추가 수정: AI_SERVER_AUTH_FAILED·QUOTA_EXCEEDED 오류 코드")
    class ErrorCodes {
        private static final String TOKEN_MARK = "internal-token-SECRET-5a9e";
        private static final String KEY_MARK = "sk-proj-FAKE-KEY-SECRET-77c3";
        private static final String EXAM_MARK = "EXAM-RAW-SECRET-Wo-Fo-C-001";

        private Logger aiLog;
        private ListAppender<ILoggingEvent> logs;

        @BeforeEach
        void attach() {
            aiLog = (Logger) LoggerFactory.getLogger(ServerReportAi.class);
            logs = new ListAppender<>();
            logs.start();
            aiLog.addAppender(logs);
        }

        @AfterEach
        void detach() {
            aiLog.detachAppender(logs);
        }

        private ApiException fail(HttpStatus status, MediaType type, String body) {
            var resp = withStatus(status);
            if (type != null) {
                resp = resp.contentType(type);
            }
            if (body != null) {
                resp = resp.body(body);
            }
            server.expect(org.springframework.test.web.client.ExpectedCount.once(), requestTo(URL)).andRespond(resp);
            Throwable t = catchThrowable(() -> ai.draft(1, summary()));
            server.verify(); // 정확히 1번 요청(재시도 없음)
            assertThat(t).isInstanceOf(ApiException.class).hasNoCause();
            return (ApiException) t;
        }

        private void assertNoSecret(ApiException e) {
            assertThat(e.getMessage()).doesNotContain(TOKEN_MARK, KEY_MARK, EXAM_MARK, "sk-", "AI_SERVER_TOKEN");
            for (ILoggingEvent ev : logs.list) {
                assertThat(ev.getFormattedMessage()).doesNotContain(TOKEN_MARK, KEY_MARK, EXAM_MARK, "sk-");
                assertThat(ev.getThrowableProxy()).as("로그에 예외(응답 원문 포함 가능) 없음").isNull();
            }
        }

        @Test
        @DisplayName("401 → 503 AI_SERVER_AUTH_FAILED, 사용자 문구는 관리자 문의만, AI_SERVER_TOKEN 안내는 로그에만")
        void authFailed() {
            ApiException e = fail(HttpStatus.UNAUTHORIZED, MediaType.APPLICATION_JSON,
                    "{\"message\":\"인증이 필요합니다. " + TOKEN_MARK + "\"}");
            assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getCode()).isEqualTo("AI_SERVER_AUTH_FAILED");
            assertThat(e.getMessage()).isEqualTo(AUTH_FAILED_MSG).doesNotContain("AI_SERVER_TOKEN", "토큰", "401");
            assertThat(logs.list).anySatisfy(ev -> {
                assertThat(ev.getLevel()).isEqualTo(Level.WARN);
                assertThat(ev.getFormattedMessage()).contains("AI_SERVER_TOKEN", "examId=1");
            });
            assertNoSecret(e);
        }

        @Test
        @DisplayName("401 본문이 비어 있어도 AI_SERVER_AUTH_FAILED")
        void authFailedEmptyBody() {
            ApiException e = fail(HttpStatus.UNAUTHORIZED, null, null);
            assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getCode()).isEqualTo("AI_SERVER_AUTH_FAILED");
            assertThat(e.getMessage()).isEqualTo(AUTH_FAILED_MSG);
        }

        @Test
        @DisplayName("Python 503 {error:{code:QUOTA_EXCEEDED}} → Spring 503 QUOTA_EXCEEDED")
        void quotaExceeded() {
            ApiException e = fail(HttpStatus.SERVICE_UNAVAILABLE, MediaType.APPLICATION_JSON,
                    "{\"error\":{\"code\":\"QUOTA_EXCEEDED\",\"message\":\"AI 사용 한도를 초과했습니다. " + KEY_MARK + " " + EXAM_MARK + "\"}}");
            assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getCode()).isEqualTo("QUOTA_EXCEEDED");
            assertThat(e.getMessage()).isEqualTo(QUOTA_MSG);
            assertNoSecret(e);
        }

        @Test
        @DisplayName("QUOTA_EXCEEDED는 charset 붙은 JSON·추가 필드가 있어도 인식")
        void quotaExceededWithCharsetAndExtraFields() {
            ApiException e = fail(HttpStatus.SERVICE_UNAVAILABLE, MediaType.parseMediaType("application/json; charset=utf-8"),
                    "{\"extra\":1,\"error\":{\"message\":\"x\",\"code\":\"QUOTA_EXCEEDED\",\"detail\":{\"a\":[1,2]}}}");
            assertThat(e.getCode()).isEqualTo("QUOTA_EXCEEDED");
            assertThat(e.getMessage()).isEqualTo(QUOTA_MSG);
        }

        @ParameterizedTest(name = "503 {0} → 일반 503(코드 없음)")
        @CsvSource(delimiter = '|', value = {
                "빈 본문|",
                "공백 본문|'   '",
                "잘못된 JSON|{not json",
                "잘린 JSON|{\"error\":{\"code\":\"QUOTA_EXC",
                "HTML|<html>Service Unavailable</html>",
                "다른 오류 코드|{\"error\":{\"code\":\"LLM_CALL_FAILED\",\"message\":\"m\"}}",
                "소문자 코드|{\"error\":{\"code\":\"quota_exceeded\"}}",
                "최상위 code|{\"code\":\"QUOTA_EXCEEDED\"}",
                "error가 문자열|{\"error\":\"QUOTA_EXCEEDED\"}",
                "code가 숫자|{\"error\":{\"code\":503}}",
                "code가 null|{\"error\":{\"code\":null}}",
                "code가 객체|{\"error\":{\"code\":{\"v\":\"QUOTA_EXCEEDED\"}}}",
                "배열|[{\"error\":{\"code\":\"QUOTA_EXCEEDED\"}}]",
                "JSON null|null",
                "message만|{\"message\":\"AI 사용 한도를 넘었습니다.\"}",
        })
        void generic503(String name, String body) {
            MediaType type = body != null && body.startsWith("<") ? MediaType.TEXT_HTML : MediaType.APPLICATION_JSON;
            ApiException e = fail(HttpStatus.SERVICE_UNAVAILABLE, type, body);
            assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(e.getCode()).as(name).isNull();
            assertThat(e.getMessage()).isEqualTo(UNAVAILABLE_MSG);
            assertNoSecret(e);
        }

        @Test
        @DisplayName("잘못된 JSON 본문 속 비밀값은 메시지·로그에 남지 않는다")
        void invalidJsonWithSecretsNotLogged() {
            ApiException e = fail(HttpStatus.SERVICE_UNAVAILABLE, MediaType.APPLICATION_JSON,
                    "{broken " + TOKEN_MARK + " " + KEY_MARK + " " + EXAM_MARK);
            assertThat(e.getCode()).isNull();
            assertNoSecret(e);
        }

        @ParameterizedTest(name = "HTTP {0} + QUOTA_EXCEEDED 본문 → {1}, 코드 없음(503만 한도 초과로 본다)")
        @CsvSource({"429, 503", "500, 502", "502, 502", "504, 502"})
        void quotaBodyOnOtherStatusIsNotQuota(int status, int expected) {
            ApiException e = fail(HttpStatus.valueOf(status), MediaType.APPLICATION_JSON,
                    "{\"error\":{\"code\":\"QUOTA_EXCEEDED\",\"message\":\"x\"}}");
            assertThat(e.getStatus().value()).isEqualTo(expected);
            assertThat(e.getCode()).isNull();
        }

        @Test
        @DisplayName("401 본문에 QUOTA_EXCEEDED가 있어도 인증 실패가 우선")
        void authWinsOverQuotaBody() {
            ApiException e = fail(HttpStatus.UNAUTHORIZED, MediaType.APPLICATION_JSON,
                    "{\"error\":{\"code\":\"QUOTA_EXCEEDED\"}}");
            assertThat(e.getCode()).isEqualTo("AI_SERVER_AUTH_FAILED");
        }

        @Test
        @DisplayName("200 빈 응답 → 502(유효하지 않음), 코드 없음")
        void emptySuccessBody() {
            server.expect(requestTo(URL)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
            Throwable t = catchThrowable(() -> ai.draft(1, summary()));
            assertThat(t).isInstanceOf(ApiException.class);
            assertThat(((ApiException) t).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertThat(((ApiException) t).getCode()).isNull();
        }

        @Test
        @DisplayName("200 잘못된 JSON → 502(응답 처리 실패), 원문 미노출")
        void malformedSuccessBody() {
            server.expect(requestTo(URL)).andRespond(withSuccess("{\"content\":\"" + EXAM_MARK + "\", broken",
                    MediaType.APPLICATION_JSON));
            Throwable t = catchThrowable(() -> ai.draft(1, summary()));
            assertThat(t).isInstanceOf(ApiException.class).hasMessage(UNPROCESSABLE).hasNoCause();
            assertThat(((ApiException) t).getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
            assertNoSecret((ApiException) t);
        }
    }
}
