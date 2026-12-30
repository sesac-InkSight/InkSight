package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.exam.ExamDocument;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 앞에서 본 대상을 다시 말한 반응(PSV 둘째 경우)은 말에서 찾아 후보로 표시한다. 워크북 106쪽 */
class PerseverationWordsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "아까 그 박쥐가 또 있네요 | true",
            "또 그 사람들이에요       | true",
            "또 나왔네, 나비          | true",
            "앞 카드에서 본 곰이에요  | true",
            "또 여기는 꽃 같아요      | false",  // '또'는 흔히 '그리고'라는 뜻이다
            "또 그 옆에 나무가 있어요 | false",
            "앞에서 본 사람 얼굴      | false",  // 정면에서 본 모습
            "박쥐                     | false",
    })
    void flagsWordsThatPointBackToAnEarlierResponse(String response, boolean flagged) {
        ExamDocument.Response r = response("II", response, "Wo Fo A 4.5");

        CodingService.markPerseveration(List.of(response("I", "나비", "Wo Fo A P 1.0"), r));

        assertThat(r.getCoding().getRuleIssues()).hasSize(flagged ? 1 : 0);
    }

    @ParameterizedTest
    @CsvSource({"Wo Fo A 4.5 PSV", "Wo Fo A P 1.0"})
    void flagsOnceAndNotWhenAlreadyScored(String code) {
        ExamDocument.Response r = response("I", "아까 그 나비", code);

        CodingService.markPerseveration(List.of(response("I", "나비", "Wo Fo A P 1.0"), r));

        // PSV를 이미 붙였으면 표시하지 않고, 같은 카드 채점 비교에 걸렸으면 한 번만 표시한다
        assertThat(r.getCoding().getRuleIssues()).hasSize(code.contains("PSV") ? 0 : 1);
    }

    private static ExamDocument.Response response(String card, String text, String code) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard(card);
        r.setResponse(text);
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode(code);
        r.setCoding(c);
        return r;
    }
}
