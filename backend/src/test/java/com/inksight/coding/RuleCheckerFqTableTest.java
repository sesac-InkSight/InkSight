package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.AppProperties;
import com.inksight.refdata.ReferenceData;
import java.util.List;
import org.junit.jupiter.api.Test;

/** AI 서버로 보내는 형태질 표 항목. 평가(ai-server/eval/fq_table.py entries)와 같은 규칙인지 본다 */
class RuleCheckerFqTableTest {
    private final ReferenceData ref = new ReferenceData(new AppProperties(null, "../private-data", null, null, null));
    private final RuleChecker rules = new RuleChecker(ref, new LocationJudge(ref));

    @Test
    void choosesHighestEligibleZActivity() {
        var code = CodeLine.parse("WS+ Fo A 1.0");
        rules.check("I", "", "", List.of(), code, List.of("ZW", "ZA", "ZS"), null, true);
        assertThat(code.z).isEqualTo(4.0);
    }

    @Test
    void manualZCannotUseValuesFromIneligibleActivities() {
        rules.checkZValue("I", CodeLine.parse("Wo Fo A 1.0"));
        assertThatThrownBy(() -> rules.checkZValue("I", CodeLine.parse("Wo Fo A 6.0")))
                .isInstanceOf(CodeLine.CodeFormatException.class);
        assertThatThrownBy(() -> rules.checkZValue("I", CodeLine.parse("D+ Fo A 1.0")))
                .isInstanceOf(CodeLine.CodeFormatException.class);
        assertThatThrownBy(() -> rules.checkZValue("III", CodeLine.parse("W+ Fo A 3.0")))
                .isInstanceOf(CodeLine.CodeFormatException.class);
    }

    @Test
    void rejectsContentCombinationsDuringConfirmation() {
        for (String contents : List.of("Na,Bt,Ls", "Bt,Ls", "Xy,An")) {
            // 기존 검사 자료를 읽을 때와 새 확정 때의 검사를 분리한다.
            var code = CodeLine.parse("Do Fo " + contents);
            assertThatThrownBy(() -> code.validateFor("I")).isInstanceOf(CodeLine.CodeFormatException.class);
        }
    }

    private List<String> items(List<CodingAi.FqEntry> entries) {
        return entries.stream().map(CodingAi.FqEntry::item).toList();
    }

    @Test
    void wholeUsesOnlyWItems() {
        var w = rules.fqEntries("V", "W", List.of("D4"), false);
        assertThat(w).isNotEmpty();
        assertThat(w).allMatch(e -> List.of("o", "u", "-").contains(e.fq()));
        // 같은 이름은 방향 조건이 다를 때만 두 번 나온다
        assertThat(w.stream().map(e -> e.item() + "|" + e.rot()).toList()).doesNotHaveDuplicates();
    }

    @Test
    void spaceAddsSVariant() {
        var plain = rules.fqEntries("III", "Dd", List.of("Dd23"), false);
        var withSpace = rules.fqEntries("III", "Dd", List.of("Dd23"), true);
        assertThat(withSpace.size()).isGreaterThan(plain.size());
        assertThat(items(withSpace)).containsAll(items(plain));
    }

    @Test
    void rotatedItemsKeepTheirRotation() {
        // 카드 V W에는 거꾸로(v) 전용 항목이 있다. 같은 이름이라도 방향이 다르면 따로 남는다
        var w = rules.fqEntries("V", "W", List.of(), false);
        assertThat(w).anyMatch(e -> "v".equals(e.rot()));
        assertThat(w).anyMatch(e -> e.rot() == null);
    }

    @Test
    void popularsByArea() {
        assertThat(rules.popularEntries("V", "W", List.of())).extracting(CodingAi.PopularEntry::description)
                .anyMatch(d -> d.contains("박쥐"));
        assertThat(rules.popularEntries("V", "D", List.of("D9"))).isEmpty();
    }

    @Test
    void wholeResponseGetsAllPopularsOfCard() {
        // 카드 VIII의 평범반응은 D1(동물)뿐이지만, W 반응 안의 D1 동물도 P라서 W면 함께 보낸다
        assertThat(rules.popularEntries("VIII", "W", List.of())).extracting(CodingAi.PopularEntry::description)
                .anyMatch(d -> d.contains("D1"));
    }

    @Test
    void namedPopularsCarryNamesForAiServer() {
        // 12-12: 카드 I은 박쥐·나비라는 이름이 있어야 P(랍스타는 아님). 카드 VIII은 동물이면 되므로 이름 없음
        assertThat(rules.popularEntries("I", "W", List.of()).get(0).names()).containsExactly("박쥐", "나비");
        assertThat(rules.popularEntries("VIII", "D", List.of("D1")).get(0).names()).isEmpty();
    }

    @Test
    void noAreaGivesEmptyList() {
        assertThat(rules.fqEntries("I", null, List.of(), false)).isEmpty();
    }

    @Test
    void humanCodeFilledWithoutMismatchWhenAiGaveNone() {
        // AI 서버는 GHR/PHR을 내지 않는다. 프로그램이 채우기만 하고 "규칙과 다름"으로 보지 않는다
        CodeLine code = CodeLine.parse("D+ Mao 2 H P 3.0 COP");
        assertThat(rules.applyHumanCode("III", code)).isNull();
        assertThat(code.specials).contains("GHR");
    }

    @Test
    void humanCodeMismatchKeptWhenAiGaveOtherOne() {
        CodeLine code = CodeLine.parse("D+ Mao 2 H P 3.0 COP PHR");
        assertThat(rules.applyHumanCode("III", code)).contains("GHR");
        assertThat(code.specials).contains("GHR").doesNotContain("PHR");
    }
}
