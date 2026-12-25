package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.refdata.ReferenceData;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 규칙 재확인(check)과 확정 전 경고(confirmationWarnings). Z 점수 채우기는 RuleCheckerZTest */
class RuleCheckerTest {
    private final ReferenceData ref = new ReferenceData(new AppProperties(null, "../private-data", null, null, null));
    private final RuleChecker rules = new RuleChecker(ref, new LocationJudge(ref));

    private List<String> check(String text, String response, String activity, String fqItem, boolean popularFromList) {
        return rules.check("V", response, "", List.of(), CodeLine.parseForCalculation(text), activity, fqItem,
                popularFromList);
    }

    @Test
    void formQualityIsRecheckedOnlyWhenAiPickedNoTableItem() {
        assertThat(check("Wo Fu A P", "박쥐", null, null, true)).anyMatch(i -> i.startsWith("형태질:"));
        assertThat(check("Wo Fo A P", "박쥐", null, null, true)).noneMatch(i -> i.startsWith("형태질:"));
        assertThat(check("Wo Fu A P", "박쥐", null, "박쥐", true)).noneMatch(i -> i.startsWith("형태질:"));
    }

    @Test
    void popularIsRecheckedOnlyWhenNotDecidedFromList() {
        assertThat(check("Wo Fo A", "박쥐", null, "박쥐", false)).anyMatch(i -> i.contains("P가 없습니다"));
        assertThat(check("Wo Fo A P", "돌", null, "돌", false)).anyMatch(i -> i.contains("찾지 못했습니다"));
        assertThat(check("Wo Fo A", "박쥐", null, "박쥐", true)).noneMatch(i -> i.startsWith("평범반응:"));
    }

    @Test
    void organizationThatContradictsTheCodeIsReported() {
        assertThat(check("Do Fo A", "", "ZA", "x", true)).anyMatch(i -> i.contains("발달질 + 또는 v/+일 때만"));
        assertThat(check("D+ Fo A", "", "ZS", "x", true)).anyMatch(i -> i.contains("흰 공간(S)을 쓰지 않았습니다"));
        assertThat(check("D+ Fo A", "", "ZW", "x", true)).anyMatch(i -> i.contains("반응영역이 W가 아닙니다"));
        assertThat(check("Wv Fo A", "", "ZW", "x", true)).anyMatch(i -> i.contains("발달질 v에는"));
    }

    @Test
    void confirmationWarnsAboutZValuesAndAreasNotInTheCardTable() {
        double zw = ref.zValue("V", "W");
        CodeLine right = CodeLine.parseForCalculation("Wo Fo A " + zw);
        assertThat(rules.confirmationWarnings("V", right)).isEmpty();
        assertThat(right.z).isEqualTo(zw); // 확인만 하고 값은 바꾸지 않는다

        assertThat(rules.confirmationWarnings("V", CodeLine.parseForCalculation("Wo Fo A 6.4")))
                .anyMatch(w -> w.contains("가운데 하나여야 합니다"));
        assertThat(rules.confirmationWarnings("V", CodeLine.parseForCalculation("D98o Fo A")))
                .anyMatch(w -> w.contains("영역표에 D98"));
        assertThat(rules.confirmationWarnings("V", CodeLine.parseForCalculation("Dd99o Fo A"))).isEmpty();
        // 기호 조합 경고도 함께 알린다
        assertThat(rules.confirmationWarnings("V", CodeLine.parseForCalculation("Wo FCo A " + zw)))
                .anyMatch(w -> w.contains("무채색 카드"));
    }

    @Test
    void whiteSpaceResponseIsCheckedAgainstSAreaItemsToo() {
        // AI 서버에 보낸 목록(fqEntries)과 다시 확인하는 쪽이 같은 영역을 찾아야 한다. 흰 영역에만 있는 항목을 표에서 고른다
        var plain = rules.fqEntries("III", "Dd", List.of("Dd23"), false).stream().map(CodingAi.FqEntry::item).toList();
        var whiteOnly = rules.fqEntries("III", "Dd", List.of("Dd23"), true).stream()
                .filter(e -> e.item().split("[(,，]")[0].trim().length() >= 2)
                .filter(e -> plain.stream().noneMatch(p -> p.contains(e.item().split("[(,，]")[0].trim())))
                .findFirst().orElseThrow();
        CodeLine code = CodeLine.parseForCalculation("DdSo F" + ("u".equals(whiteOnly.fq()) ? "-" : "u") + " A");

        assertThat(rules.check("III", whiteOnly.item(), "", List.of("Dd23"), code, null, null, true))
                .anyMatch(i -> i.startsWith("형태질:") && i.contains("DdS23"));
    }
}
