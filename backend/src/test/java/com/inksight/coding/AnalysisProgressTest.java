package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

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
}
