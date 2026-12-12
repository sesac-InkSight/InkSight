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
            "W", List.of(), false, false, 1);

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        ai = new ServerCodingAi(builder.build());
    }

    @Test
    void sendsSpecBodyAndReadsReply() {
        server.expect(requestTo("http://ai/coding/suggest")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"exam_id":12,"response_no":1,"card_no":1,"response":"천사",
                         "reason":"날개를 펴고 서 있는 모습이라서",
                         "location":{"code":"W","area_codes":[],"space_candidate":false,"uncertain":false}}""", true))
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
}
