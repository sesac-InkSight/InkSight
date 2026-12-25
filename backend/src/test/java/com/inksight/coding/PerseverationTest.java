package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.exam.ExamDocument;
import java.util.List;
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

    @Test
    void codesWithRuleWarningsStillIgnorePopular() {
        // W인데 Z가 없는 부호처럼 규칙 경고가 있어도 P를 빼고 비교한다
        assertThat(CodingService.sameForPerseveration("Wo Fo A P", "Wo Fo A")).isTrue();
        assertThat(CodingService.sameForPerseveration("Wo Fo A P", "Wo Fu A")).isFalse();
    }

    @Test
    void differentAreasAreNotPerseveration() {
        // AI 부호에는 영역 번호가 없어서 D1과 D3이 둘 다 "Do Fo A"다. 영역이 다르면 반복이 아니다
        assertThat(CodingService.sameForPerseveration(coding("D1"), coding("D3"))).isFalse();
        assertThat(CodingService.sameForPerseveration(coding("D1"), coding("D1"))).isTrue();
        assertThat(CodingService.sameForPerseveration(coding("D1", "D3"), coding("D3", "D1"))).isTrue();
        assertThat(CodingService.sameForPerseveration(coding(), coding())).isTrue(); // W는 번호가 없다
    }

    private static ExamDocument.Coding coding(String... areas) {
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode("Do Fo A");
        c.setAreaCodes(List.of(areas));
        return c;
    }
}
