package com.inksight.score;

import com.inksight.common.ApiException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SummaryErrorMessageTest {

    @ParameterizedTest
    @CsvSource({
            "core, R, 핵심 R:",
            "mediation, XA%, 중재 XA%:",
            "core, EB, 핵심 EB 왼쪽 값:",
    })
    void errorNamesTheCellAsTheScreenDoes(String section, String key, String start) {
        ExamSummaryDto saved = new ExamSummaryDto();
        saved.getCore().put("R", 14);
        saved.getCore().put("EB", Map.of("left", 1, "right", 0.5));
        saved.getMediation().put("XA%", 0.5);
        ExamSummaryDto typed = new ExamSummaryDto();
        typed.sections().get(section).put(key, "EB".equals(key) ? Map.of("left", "a") : "a");

        ApiException e = assertThrows(ApiException.class, () -> saved.update(typed));

        assertThat(e.getMessage()).startsWith(start);
    }
}
