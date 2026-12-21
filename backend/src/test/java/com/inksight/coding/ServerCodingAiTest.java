package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Spring → AI 서버 요청·응답 형식(노션 API 명세서)과 오류 처리 */
class ServerCodingAiTest {
    private MockRestServiceServer server;
    private ServerCodingAi ai;

    private static final CodingAi.Request REQ = new CodingAi.Request(12, 1, "I", "천사", "날개를 펴고 서 있는 모습이라서",
            "W", List.of(), false, false, 1, List.of(), null, List.of(), List.of());

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        ai = new ServerCodingAi(builder.build());
    }

    @Test
    void sendsFqTableAndReadsChosenItem() {
        CodingAi.Request req = new CodingAi.Request(12, 2, "V", "박쥐", "날개", "W", List.of(), false, false, 0,
                List.of(new CodingAi.FqEntry("박쥐", "o", null), new CodingAi.FqEntry("괴물", "u", "v")), ">",
                List.of(new CodingAi.PopularEntry("W를 박쥐 또는 나비로 지각한 반응", List.of("A"), List.of("박쥐", "나비"))),
                List.of("1번 표시: D4 경계에 걸쳐 있음"));
        server.expect(requestTo("http://ai/coding/suggest"))
                .andExpect(content().json("""
                        {"fq_table":[{"item":"박쥐","fq":"o","rot":null},{"item":"괴물","fq":"u","rot":"v"}],
                         "rotation":">","populars":[{"description":"W를 박쥐 또는 나비로 지각한 반응","contents":["A"],
                                      "names":["박쥐","나비"]}],
                         "location_notes":["1번 표시: D4 경계에 걸쳐 있음"]}"""))
                .andRespond(withSuccess("""
                        {"exam_id":12,"response_no":2,"dq":"o","determinants":["F"],"fq":"o","pair":false,
                         "contents":["A"],"popular":true,"z_activity":"ZW","specials":[],"space":false,
                         "evidence":"박쥐","confidence":0.9,"response_masked":"박쥐","reason_masked":"날개",
                         "ai_model":"gpt-6.1-terra","prompt_version":5,"fq_item":"박쥐","p_source":"list",
                         "uncertain_fields":["det"],"alternatives":[{"field":"det","value":"FM"}]}""",
                        MediaType.APPLICATION_JSON));

        CodingAi.Suggestion s = ai.suggest(req);

        assertThat(s.fqItem()).isEqualTo("박쥐");
        assertThat(s.promptVersion()).isEqualTo("5");
        assertThat(s.popularFromList()).isTrue();
        server.verify();
    }

    @Test
    void popularDecidedByTableIsNotRecheckedBySpring() {
        CodingAi.Request req = new CodingAi.Request(12, 3, "VIII", "곰", "", "W", List.of(), false, false, 0,
                List.of(), null, List.of(new CodingAi.PopularEntry("D1을 전체동물 형상으로 지각한 반응", List.of("A"))),
                List.of());
        server.expect(requestTo("http://ai/coding/suggest"))
                .andRespond(withSuccess("""
                        {"exam_id":12,"response_no":3,"dq":"+","determinants":["FMa"],"fq":"o","pair":false,
                         "contents":["A"],"popular":true,"z_activity":"ZW","specials":[],"space":false,
                         "evidence":"곰","confidence":0.9,"response_masked":"곰","reason_masked":"",
                         "ai_model":"gpt-6.1-terra","prompt_version":4,"p_source":"table"}""",
                        MediaType.APPLICATION_JSON));

        assertThat(ai.suggest(req).popularFromList()).isTrue();
        server.verify();
    }

    @Test
    void sendsSpecBodyAndReadsReply() {
        server.expect(requestTo("http://ai/coding/suggest")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"exam_id":12,"response_no":1,"card_no":1,"response":"천사",
                         "reason":"날개를 펴고 서 있는 모습이라서",
                         "location":{"code":"W","area_codes":[],"space_candidate":false,"uncertain":false},
                         "fq_table":[],"rotation":null,"populars":[],"location_notes":[]}""", true))
                .andRespond(withSuccess("""
                        {"exam_id":12,"response_no":1,"dq":"+","determinants":["Mp"],"fq":"o","pair":false,
                         "contents":["(H)","Cg"],"popular":false,"z_activity":"ZW","specials":[],"space":false,
                         "evidence":"날개를 펴고","confidence":0.88,"response_masked":"천사",
                         "reason_masked":"날개를 펴고 서 있는 모습이라서","ai_model":"claude-sonnet-5-5","prompt_version":1}""",
                        MediaType.APPLICATION_JSON));

        CodingAi.Suggestion s = ai.suggest(REQ);

        assertThat(s.determinants()).containsExactly("Mp");
        assertThat(s.zActivity()).isEqualTo("ZW");
        assertThat(s.confidence()).isEqualTo(0.88);
        assertThat(s.aiModel()).isEqualTo("claude-sonnet-5-5");
        assertThat(s.promptVersion()).isEqualTo("1");
        assertThat(ai.maxTries()).isEqualTo(1);
        assertThat(s.uncertainFields()).isEmpty();
        assertThat(s.alternatives()).isEmpty();
        server.verify();
    }

    @Test
    void readsReviewHintsAndDropsUnknownOrUnflaggedOnes() {
        server.expect(requestTo("http://ai/coding/suggest"))
                .andRespond(withSuccess("""
                        {"exam_id":12,"response_no":1,"dq":"+","determinants":["Mp"],"fq":"o","pair":false,
                         "contents":["(H)","Cg"],"popular":false,"z_activity":"ZW","specials":[],"space":false,
                         "evidence":"날개를 펴고","confidence":0.6,"ai_model":"gpt-6.1-terra","prompt_version":7,
                         "uncertain_fields":["det","cont","det","nope","sp"],
                         "alternatives":[{"field":"det","value":" Ma "},{"field":"det","value":"FC"},
                                         {"field":"fq","value":"u"},{"field":"cont","value":""},
                                         {"field":"sp","value":"GHR"}]}""",
                        MediaType.APPLICATION_JSON));

        CodingAi.Suggestion s = ai.suggest(REQ);

        // 모르는 칸 이름과 겹친 칸은 버리고, 최대 3개
        assertThat(s.uncertainFields()).containsExactly("det", "cont", "sp");
        // 확인 필요 칸이 아닌 대안(fq)과 빈 값은 버리고, 칸마다 처음 것 하나
        assertThat(s.alternatives()).containsExactly(new CodingAi.Alternative("det", "Ma"),
                new CodingAi.Alternative("sp", "GHR"));
        server.verify();
    }

    @Test
    void badGatewayMeansNoSuggestionForThatResponse() {
        server.expect(requestTo("http://ai/coding/suggest"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"AI 부호 제안을 만들지 못했습니다.\"}"));
        assertThatThrownBy(() -> ai.suggest(REQ)).isInstanceOf(CodingAi.NoSuggestionException.class);
    }

    @Test
    void connectionFailureStopsAnalysis() {
        server.expect(requestTo("http://ai/coding/suggest")).andRespond(req -> {
            throw new IOException("연결 거부");
        });
        assertThatThrownBy(() -> ai.suggest(REQ)).isInstanceOf(CodingAi.AiUnavailableException.class);
    }

    @Test
    void quotaExceededStopsAnalysisWithReason() {
        server.expect(requestTo("http://ai/coding/suggest"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"AI 사용 한도를 넘었습니다.\"}"));
        assertThatThrownBy(() -> ai.suggest(REQ)).isInstanceOf(CodingAi.AiQuotaExceededException.class);
    }
}
