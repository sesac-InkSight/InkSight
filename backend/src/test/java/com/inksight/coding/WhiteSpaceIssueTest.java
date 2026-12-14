package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** [전체(W)] 안에서 흰 공간을 짚었는데 부호에 S가 없으면 "확인 필요"로 알린다(12-13) */
class WhiteSpaceIssueTest {

    @Test
    void W_안에서_흰_공간을_짚었는데_S가_없으면_알린다() {
        assertThat(CodingService.whiteSpaceIssue(true, 1, true, false)).isEqualTo(CodingService.WHITE_SPACE_ISSUE);
    }

    @Test
    void S가_있거나_흰_공간을_안_짚었으면_알리지_않는다() {
        assertThat(CodingService.whiteSpaceIssue(true, 1, true, true)).isNull(); // 부호에 S 있음
        assertThat(CodingService.whiteSpaceIssue(true, 1, false, false)).isNull(); // 잉크만 짚음
    }

    @Test
    void 표시_없는_W와_W가_아닌_반응은_알리지_않는다() {
        // 표시 없이 W만 누르면 S 후보는 늘 켜져 있으니(말로 정함) 알리지 않는다
        assertThat(CodingService.whiteSpaceIssue(true, 0, true, false)).isNull();
        // D 반응의 동그라미는 흰 공간을 함께 감싸는 일이 흔하다
        assertThat(CodingService.whiteSpaceIssue(false, 2, true, false)).isNull();
    }
}
