package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 같은 카드 반복(PSV) 후보 비교. 워크북 106쪽 */
class PerseverationTest {

    @Test
    void popularNeedNotRepeat() {
        // 카드 V "박쥐(Wo Fo A P 1.0)" 다음 "새"는 P만 빼고 같으므로 PSV 후보
        assertThat(CodingService.sameForPerseveration("Wo Fo A P 1.0", "Wo Fo A 1.0")).isTrue();
    }

    @Test
    void specialScoresIgnoredButOtherCodesMustMatch() {
        assertThat(CodingService.sameForPerseveration("Wo Fo A P 1.0 PER", "Wo Fo A P 1.0")).isTrue();
        assertThat(CodingService.sameForPerseveration("Wo Fo A P 1.0", "Wo Fu A 1.0")).isFalse();
        assertThat(CodingService.sameForPerseveration("Wo Fo A P 1.0", "Wo Fo Ad 1.0")).isFalse();
    }
}
