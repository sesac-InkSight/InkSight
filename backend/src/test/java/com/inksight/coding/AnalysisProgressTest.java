package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 결과지 분석 진행률: 끝난 반응 수와 걸린 시간으로 전체 예상 시간을 짐작한다. */
class AnalysisProgressTest {

    @Test
    void beforeAnyResponseFinishesTheFallbackTimeIsUsed() {
        // 반응 14개를 10개씩 동시에 보내면 두 묶음이다
        AnalysisProgress p = new AnalysisProgress(14, 10, 1_000);
        assertThat(p.done()).isZero();
        assertThat(p.averageMs()).isEqualTo(-1);
        assertThat(p.expectedMs(20_000)).isEqualTo(40_000);
        assertThat(p.elapsedMs(6_000)).isEqualTo(5_000);
    }

    @Test
    void finishedResponsesReplaceTheFallbackWithTheirAverage() {
        AnalysisProgress p = new AnalysisProgress(14, 10, 0);
        p.finished(10_000);
        p.finished(14_000);
        assertThat(p.done()).isEqualTo(2);
        assertThat(p.averageMs()).isEqualTo(12_000);
        assertThat(p.expectedMs(20_000)).isEqualTo(24_000);
    }

    @Test
    void oneResponseOrZeroConcurrencyStillGivesOneRound() {
        assertThat(new AnalysisProgress(1, 10, 0).expectedMs(20_000)).isEqualTo(20_000);
        assertThat(new AnalysisProgress(3, 0, 0).expectedMs(1_000)).isEqualTo(3_000);
        assertThat(new AnalysisProgress(0, 10, 0).expectedMs(1_000)).isZero();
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
