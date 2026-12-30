package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 결과지 분석 진행 상황: 뒤에서 기다리는 사람에게 보여 줄 예상 시간 */
class AnalysisProgressTest {

    @Test
    void remainingTimeCountsRoundsAndNeverGoesBelowZero() {
        // 반응 14개를 10개씩 동시에 보내면 두 묶음이다
        AnalysisProgress p = new AnalysisProgress(14, 10, 1_000);
        assertThat(p.remainingMs(20_000, 6_000)).isEqualTo(35_000);
        assertThat(p.remainingMs(20_000, 60_000)).isZero();
        assertThat(new AnalysisProgress(1, 10, 0).remainingMs(20_000, 0)).isEqualTo(20_000);
    }

    @Test
    void waitingTimeFollowsTheSlotThatFreesUpFirst() {
        List<Long> running = List.of(10_000L, 20_000L, 30_000L);
        assertThat(AnalysisProgress.waitMs(3, running, List.of())).isEqualTo(10_000);
        // 앞의 두 건이 10초, 20초에 빈 자리로 들어가 50초, 25초에 끝난다. 나는 25초에 빈 자리로 들어간다
        assertThat(AnalysisProgress.waitMs(3, running, List.of(40_000L, 5_000L))).isEqualTo(25_000);
        assertThat(AnalysisProgress.waitMs(3, List.of(10_000L), List.of())).isZero();
    }
}
