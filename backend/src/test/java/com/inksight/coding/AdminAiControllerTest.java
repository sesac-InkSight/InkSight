package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AdminAiControllerTest {

    @Test
    void 내려받기는_화면과_같은_조건으로_거른다() {
        AiAccuracyService service = mock(AiAccuracyService.class);
        LocalDate day = LocalDate.of(2026, 12, 1);

        new AdminAiController(service).export(day, day, "claude-sonnet-5-5", "2");

        verify(service).latest(day, day, "claude-sonnet-5-5", "2");
    }

    /** ai-server/eval/feedback_report.py가 이 이름으로 읽는다. 이름이 바뀌면 스크립트는 오류 없이 값이 없다고 본다 */
    @Test
    void 내려받은_파일의_항목_이름과_값() {
        AiAccuracyService service = mock(AiAccuracyService.class);
        AiFeedback f = new AiFeedback(1L, 2L, 3L, 4L, 5, 6, "확정", "초안", 7, "모델", "8", 0.9, true,
                LocalDateTime.of(2026, 12, 1, 9, 30, 15));
        f.setRuleIssueList("[\"불일치\"]");
        f.setResponseMasked("반응");
        f.setReasonMasked("이유");
        when(service.latest(null, null, null, null)).thenReturn(List.of(f));

        byte[] body = new AdminAiController(service).export(null, null, null, null).getBody();

        Map<?, ?> row = JsonMapper.builder().build().readValue(new String(body, StandardCharsets.UTF_8), Map.class);
        assertThat(row).isEqualTo(Map.ofEntries(
                Map.entry("feedback_id", 1), Map.entry("exam_id", 2), Map.entry("coding_id", 3),
                Map.entry("user_id", 4), Map.entry("card_no", 5), Map.entry("response_no", 6),
                Map.entry("code", "확정"), Map.entry("ai_code", "초안"), Map.entry("rule_issues", 7),
                Map.entry("rule_issue_list", List.of("불일치")), Map.entry("ai_model", "모델"),
                Map.entry("prompt_version", "8"), Map.entry("confidence", 0.9), Map.entry("is_modified", true),
                Map.entry("response_masked", "반응"), Map.entry("reason_masked", "이유"),
                Map.entry("created_at", "2026-12-01T09:30:15")));
    }
}
