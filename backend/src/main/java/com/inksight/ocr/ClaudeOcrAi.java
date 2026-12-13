package com.inksight.ocr;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Base64ImageSource;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.ImageBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.inksight.common.AppProperties;
import com.inksight.common.ApiException;
import java.util.Base64;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 1단계(전체 사진 읽기): 사진 한 장에서 카드 번호와 반응·질문 단계 글, 행 위치만 읽는다.
 * 키는 서버 환경 변수(AI_API_KEY)로만 받는다. 부호·영역 기호(W/D/Dd)는 AI가 정하지 않는다.
 */
@Component
@ConditionalOnProperty(prefix = "inksight.ai", name = "ocr-provider", havingValue = "claude")
public class ClaudeOcrAi implements OcrAi {

    static final String PROMPT = """
            이 사진은 로르샤흐 검사의 종이 기록지입니다. 사진에 적힌 것을 있는 그대로 옮겨 적고, 아래 JSON 하나만 출력하세요(설명·코드 블록 금지).

            규칙:
            - 한 장의 사진에 카드가 하나일 수도, 여러 개일 수도 있습니다("카드 I", "II번 카드" 같은 제목이나 구분선으로 나뉩니다). 카드별로 cards 항목을 따로 만들고, 반응은 자신이 속한 카드 아래에 넣으세요. 카드 구분이 전혀 없으면 cards는 하나입니다.
            - 이 사진에 반응 표가 전혀 없으면(로고, 바닥글, 요약·보고서 쪽 등) cards를 빈 배열로 두고 지어내지 마세요. 검사지는 여러 장으로 나뉘어 있을 수 있어, 이 사진은 그중 한 장일 뿐입니다.
            - 카드 번호는 제목뿐 아니라 표의 "카드" 열(행마다 I, II, III… 로 적힌 칸)에 있을 수도 있습니다. 행마다 카드가 다르면 행마다 해당 카드에 넣고, 같은 카드가 이어지면 한 cards 항목으로 묶으세요. 표의 "번호" 열은 전체 순번일 뿐이니 order에는 그 카드 안의 순서를 쓰세요.
            - 표 안의 카드 그림(잉크 얼룩)과 빨간 표시는 글이 아니므로 읽지 말고, 카드 번호는 그림으로 짐작하지 말고 적힌 글자에서만 읽으세요.
            - 카드 번호는 1~10(I~X)입니다. 번호가 보이지 않거나 확실하지 않으면 추측하지 말고 cardNo를 null로 하세요.
            - 읽을 수 없거나 확실하지 않은 글자는 추측해서 채우지 말고 needsReview를 true로 하고 note에 이유를 적으세요. 전혀 읽을 수 없는 부분은 unreadable에 적으세요.
            - needsReview는 실제로 글자가 불확실할 때만 true로 하세요. 사진이 다소 흐리거나 어두워도 글자가 분명하게 읽히면 false입니다. 일부 글자를 추측해야 하면 true입니다.
            - unreadable에는 읽지 못한 반응·질문 글만 "2번 반응 단계"처럼 적고, 제목·열 머리글·테두리 같은 것은 적지 마세요.
            - 반응(responseText)은 "반응 단계", 질문(inquiryText)은 "질문 단계"에 적힌 글입니다. 없으면 빈 문자열입니다. order는 그 카드 안에서의 순서입니다.
            - rowBox는 그 반응 행이 사진에서 차지하는 위치로, 사진 전체를 1로 본 비율(x, y는 왼쪽 위, w, h는 크기)입니다.
            - 영역 위치 코드(W/D/Dd)나 부호(결정인·내용 등)는 판단하지 마세요. regions는 항상 빈 배열입니다.
            - confidence는 0~1입니다.

            {"cards": [{"cardNo": 1~10 또는 null,
                        "responses": [{"order": 번호, "responseText": "", "inquiryText": "", "regions": [],
                                       "rowBox": {"x":0,"y":0,"w":0,"h":0}, "confidence": 0.0, "needsReview": false, "note": ""}]}],
             "unreadable": []}""";

    /** 한 장에서 읽을 수 있는 분량의 상한. 반응 한 행이 출력 약 200토큰이라 한 장에 70행 안팎까지 들어간다 */
    static final long MAX_TOKENS = 16000;

    private final AnthropicClient client;
    private final String model;

    public ClaudeOcrAi(AppProperties props) {
        String key = props.ai().apiKey();
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("inksight.ai.ocr-provider=claude 인데 AI_API_KEY가 비어 있습니다");
        }
        this.client = AnthropicOkHttpClient.builder().apiKey(key).build();
        String m = props.ai().ocrModel();
        this.model = (m == null || m.isBlank()) ? "claude-haiku-5-5" : m;
    }

    @Override
    public Result read(byte[] jpeg) {
        String b64 = Base64.getEncoder().encodeToString(jpeg);
        ContentBlockParam image = ContentBlockParam.ofImage(ImageBlockParam.builder()
                .source(Base64ImageSource.builder().data(b64).mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).build())
                .build());
        MessageCreateParams params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(MAX_TOKENS)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.MEDIUM).build())
                .addUserMessageOfContentBlockParams(List.of(image, ContentBlockParam.ofText(PROMPT)))
                .build();
        Message msg = client.messages().create(params);
        if (msg.stopReason().isPresent() && "refusal".equals(msg.stopReason().get().asString())) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "AI가 이 사진의 처리를 거절했습니다");
        }
        if (msg.stopReason().isPresent() && "max_tokens".equals(msg.stopReason().get().asString())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "한 장에 반응이 너무 많아 끝까지 읽지 못했습니다. 카드별로 나누어 찍어 다시 올려 주세요.");
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock b : msg.content()) {
            b.text().ifPresent(t -> text.append(t.text()));
        }
        return new Result(text.toString(), model, msg.usage().inputTokens(), msg.usage().outputTokens());
    }
}
