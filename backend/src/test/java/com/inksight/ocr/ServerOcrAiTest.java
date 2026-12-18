package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.inksight.common.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
