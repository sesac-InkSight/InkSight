package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** #187 저장·확정 경로. 두 응답 코드, 최종 본문, 확정 여부, 단계, 파일을 모두 정확히 본다. */
abstract class ReportSaveConfirmContract extends ReportRaceSupport {

    @Test
    @DisplayName("S01 저장 먼저 → 확정: 200/200, 새 글로 COMPLETE")
    void s01() throws Exception {
        long id = reportExam();
        Pair p = overlap(id, save(NEXT), CONFIRM);
        assertThat(p.codes()).containsExactly(200, 200);
        assertThat(p.waited()).isTrue();
        assertThat(JSON.readTree(p.second().body()).get("report").get("text").asString()).as("확정 응답의 글").isEqualTo(NEXT);
        assertFinal(id, ExamState.COMPLETE, NEXT, true);
    }

    @Test
    @DisplayName("S02 확정 먼저 → 저장: 200/409, 옛 글로 COMPLETE")
    void s02() throws Exception {
        long id = reportExam();
        Pair p = overlap(id, CONFIRM, save(NEXT));
        assertThat(p.codes()).containsExactly(200, 409);
        assertThat(p.waited()).isTrue();
        assertFinal(id, ExamState.COMPLETE, DRAFT, true);
    }
}
