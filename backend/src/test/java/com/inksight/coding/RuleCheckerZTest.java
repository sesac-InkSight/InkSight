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

    private List<String> organization(String activity, String... areas) {
        CodeLine c = new CodeLine();
        c.location = "D";
        c.dq = "+";
        c.determinants = new ArrayList<>(List.of("F"));
        c.fq = "o";
        c.contents = new ArrayList<>(List.of("A"));
        return rules.check("X", "", "", List.of(areas), c, activity, "item", true);
    }

    @Test
    void adjacencyDoesNotDependOnMarkOrder() {
        // 카드 X에서 D1-D12만 붙어 있고 D2는 둘 다와 떨어져 있다. ZA도 ZD도 될 수 있으므로 어느 순서든 알리지 않는다
        for (String[] order : new String[][] {{"D1", "D2", "D12"}, {"D1", "D12", "D2"}, {"D2", "D12", "D1"}}) {
            assertThat(organization("ZA", order)).isEmpty();
            assertThat(organization("ZD", order)).isEmpty();
        }
        // 어느 둘도 붙어 있지 않으면 ZA가, 모두 붙어 있으면 ZD가 틀렸다
        assertThat(organization("ZA", "D1", "D2", "D3")).anyMatch(i -> i.contains("ZD 후보"));
        assertThat(organization("ZD", "D4", "D5", "D10")).anyMatch(i -> i.contains("ZA 후보"));
    }
}
