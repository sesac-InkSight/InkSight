package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.inksight.common.ApiException;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Spring → AI 서버(/ocr/read) 요청·응답 형식과 오류 처리 */
class ServerOcrAiTest {
    private static final byte[] JPEG = {1, 2, 3, 4};
    private MockRestServiceServer server;
    private ServerOcrAi ai;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://ai");
        server = MockRestServiceServer.bindTo(builder).build();
        ai = new ServerOcrAi(builder.build());
    }

    private static void assertNotCalled(ServerOcrAi target, boolean expected) {
        assertThatThrownBy(() -> target.read(JPEG)).isInstanceOf(ApiException.class)
                .satisfies(x -> assertThat(OcrQuota.AI_NOT_CALLED.equals(((ApiException) x).getCode())).isEqualTo(expected));
    }

    @Test
    void marksOnlyFailuresWhereAiCouldNotHaveBeenCalled() {
        // 아무도 듣지 않는 포트: AI 서버가 꺼져 있을 때
        assertNotCalled(new ServerOcrAi(RestClient.builder().baseUrl("http://127.0.0.1:1")
                .requestFactory(new JdkClientHttpRequestFactory()).build()), true);

        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        assertNotCalled(ai, true); // AI 서버가 토큰을 거절하면 AI를 부르지 않는다

        server.reset();
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withException(new HttpTimeoutException("read")));
        assertNotCalled(ai, false); // 답을 기다리다 끊겼으면 AI는 이미 불렀을 수 있다

        server.reset();
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        assertNotCalled(ai, false);

        server.reset(); // 열 수 없는 파일: AI 서버가 부르지 않았다고 알려 준다
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"파일을 열지 못했습니다.\",\"ai_called\":false}"));
        assertNotCalled(ai, true);

        server.reset(); // AI가 읽다가 실패한 422는 토큰을 이미 썼다
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"반응이 너무 많습니다.\"}"));
        assertNotCalled(ai, false);
    }

    @Test
    void sendsJpegBytesAndReadsReply() {
        server.expect(requestTo("http://ai/ocr/read")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", "image/jpeg"))
                .andExpect(content().bytes(JPEG))
                .andRespond(withSuccess("{\"raw_text\":\"{\\\"cards\\\":[]}\",\"model\":\"m1\",\"input_tokens\":7,\"output_tokens\":3}",
                        MediaType.APPLICATION_JSON));

        OcrAi.Result r = ai.read(JPEG);

        assertThat(r.rawText()).isEqualTo("{\"cards\":[]}");
        assertThat(r.model()).isEqualTo("m1");
        assertThat(r.inputTokens()).isEqualTo(7);
        assertThat(r.outputTokens()).isEqualTo(3);
        server.verify();
    }

    @Test
    void keepsAiServerReasonForTooLongAndHidesOtherDetails() {
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"한 장에 반응이 너무 많습니다.\"}"));
        assertThatThrownBy(() -> ai.read(JPEG)).isInstanceOf(ApiException.class)
                .hasMessage("한 장에 반응이 너무 많습니다.");

        server.reset();
        server.expect(requestTo("http://ai/ocr/read")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"AI 사용 한도를 넘었습니다.\"}"));
        assertThatThrownBy(() -> ai.read(JPEG)).isInstanceOf(ApiException.class)
                .hasMessageContaining("AI 사용량(토큰)을 모두 써서")
                .satisfies(x -> assertThat(((ApiException) x).getCode()).isEqualTo(OcrQuota.PROVIDER_EXHAUSTED));
    }
}
