package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.refdata.ReferenceData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** AI가 고른 조직화 활동을 Z 점수로 바꿀 때 규칙상 줄 수 있는 반응에만 넣는다(워크북 92쪽) */
class RuleCheckerZTest {
    private final ReferenceData ref = new ReferenceData(new AppProperties(null, "../private-data", null, null, null));
    private final RuleChecker rules = new RuleChecker(ref, new LocationJudge(ref));

    private Double z(String location, String dq, String determinant, String fq, boolean space, String activity) {
        CodeLine c = new CodeLine();
        c.location = location;
        c.space = space;
        c.dq = dq;
        c.determinants = new ArrayList<>(List.of(determinant));
        c.fq = fq;
        c.contents = new ArrayList<>(List.of("A"));
        rules.check("I", "", "", List.of(), c, activity, "item", true);
        return c.z;
    }

    @Test
    void noZWhereRulesForbidIt() {
        assertThat(z("W", "v", "F", "o", false, "ZW")).isNull(); // 발달질 v
        assertThat(z("W", "o", "C", "none", false, "ZW")).isNull(); // 형태 없음
        assertThat(z("D", "o", "F", "o", false, "ZA")).isNull(); // W가 아닌 o
    }

    @Test
    void wholeResponseWithFormGetsZwEvenWithoutActivity() {
        Double zw = ref.zValue("I", "W");
        assertThat(zw).isNotNull();
        assertThat(z("W", "o", "F", "o", false, null)).isEqualTo(zw);
        assertThat(z("W", "v", "F", "o", false, null)).isNull();
        assertThat(z("W", "o", "C", "none", false, null)).isNull();
        assertThat(z("D", "+", "F", "o", false, null)).isNull(); // W가 아니면 채우지 않는다
    }

    @Test
    void allowedActivitiesStillScored() {
        assertThat(z("D", "+", "F", "o", false, "ZA")).isEqualTo(ref.zValue("I", "adjacent"));
        assertThat(z("D", "o", "F", "o", true, "ZS")).isEqualTo(ref.zValue("I", "space"));
    }
}
