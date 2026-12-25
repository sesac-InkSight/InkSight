package com.inksight.score;

import com.inksight.score.StructuralSummaryCalculator.Item;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 구조적 요약 계산을 손으로 채점한 두 표본과 비교한다.
 * 계산표(private-data/score-tables.json)가 없으면 건너뛴다.
 */
class StructuralSummaryCalculatorTest {
    private static JsonNode tables;
    private final StructuralSummaryCalculator calc = new StructuralSummaryCalculator(null, new IndexEvaluator());

    @BeforeAll
    static void load() throws Exception {
        Path p = Path.of("../private-data/score-tables.json");
        assumeTrue(Files.exists(p), "score-tables.json 없음");
        tables = JsonMapper.builder().build().readTree(Files.readString(p));
    }

    /** 프로젝트 표본(2_참고자료/로샤검사_부호화.jpg, R=17) */
    @Test
    void projectSample() {
        List<Item> items = List.of(
                new Item("I", "W+ Mpo (H),Cg 1.0 GHR"),
                new Item("II", "D+ FC- Hd,Cg 3.0 PHR"),
                new Item("II", "D+ Mpo (2) A P 3.0 FABCOM1"),
                new Item("III", "Wo F- Xy 5.5"),
                new Item("IV", "Wo Fu (A) 1.0"),
                new Item("V", "Wo Fo A 1.0"),
                new Item("V", "Wo Fo A P 1.0 PSV"),
                new Item("VI", "Do Fu Bt"),
                new Item("VI", "Do Fo Ad P"),
                new Item("VII", "Do Mpu (2) Hd GHR"),
                new Item("VIII", "Do Fo (2) A P"),
                new Item("VIII", "Do FCu Bt"),
                new Item("VIII", "Do FCo Bt"),
                new Item("IX", "Ddo Fu (2) Ad"),
                new Item("X", "Do F- (2) A"),
                new Item("X", "Do F- (2) A"),
                new Item("X", "Do Fu (2) A"));
        Map<String, Object> v = flatten(calc.calculateSummary(items, tables));
        assertThat(v).containsEntry("R", 17)
                .containsEntry("L", 1.83)
                .containsEntry("EA", "4.5")
                .containsEntry("EBPer", "N/A")
                .containsEntry("D", "+1")
                .containsEntry("Adj D", "+1")
                .containsEntry("Zest", "20.5")
                .containsEntry("Zd", "-5")
                .containsEntry("a:p", "0:3")
                .containsEntry("WSum6", 4)
                .containsEntry("FC:CF+C", "3:0")
                .containsEntry("Afr", 0.7)
                .containsEntry("XA%", 0.76)
                .containsEntry("WDA%", 0.75)
                .containsEntry("X-%", 0.24)
                .containsEntry("X+%", 0.41)
                .containsEntry("P", 4)
                .containsEntry("W:D:Dd", "5:11:1")
                .containsEntry("GHR:PHR", "2:1")
                .containsEntry("Isol Index", 0.18)
                .containsEntry("3r+(2)/R", 0.41)
                .containsEntry("PTI", 0)
                .containsEntry("DEPI", "2")
                .containsEntry("CDI", "4 (해당)")
                .containsEntry("S-CON", "3")
                .containsEntry("HVI", "해당 없음")
                .containsEntry("OBS", "해당 없음");
    }

    @ParameterizedTest
    @CsvSource({"FABCOM2, true", "FAB2, true", "FABCOM1, false"})
    @DisplayName("PTI 3번: 수준 2 특수점수가 3개 이상이고 FABCOM2가 있으면 센다")
    void ptiCountsLevelTwoWithFabcom2(String third, boolean counted) {
        List<Item> items = List.of(
            new Item("I", "Wo Fo A 1.0 DV2"),
            new Item("II", "Do Fo A DV2"),
            new Item("III", "Do Fo A DV2 " + third));

        ExamSummaryDto dto = calc.calculateSummary(items, tables);

        // 4번(WSum6)도 함께 해당될 수 있으므로 합계가 아니라 3번이 해당됐는지를 본다
        assertThat(String.valueOf(dto.getSpecialIndices().get("PTI")).contains("Lvl2>2")).isEqualTo(counted);
    }

    @Test
    @DisplayName("구조적 요약 계산 테스트")
    void calculateSummaryTest() {
        List<Item> items = List.of(
            new Item("I", "W+ Mpo (H),Cg 1.0 GHR"),
            new Item("II", "D+ FC- Hd,Cg 3.0 PHR"),
            new Item("II", "D+ Mpo (2) A P 3.0 FABCOM1"),
            new Item("III", "Wo F- Xy 5.5"),
            new Item("IV", "Wo Fu (A) 1.0"),
            new Item("V", "Wo Fo A 1.0"),
            new Item("V", "Wo Fo A P 1.0 PSV"),
            new Item("VI", "Do Fu Bt"),
            new Item("VI", "Do Fo Ad P"),
            new Item("VII", "Do Mpu (2) Hd GHR"),
            new Item("VIII", "Do Fo (2) A P"),
            new Item("VIII", "Do FCu Bt"),
            new Item("VIII", "Do FCo Bt"),
            new Item("IX", "Ddo Fu (2) Ad"),
            new Item("X", "Do F- (2) A"),
            new Item("X", "Do F- (2) A"),
            new Item("X", "Do Fu (2) A"));

        ExamSummaryDto dto = calc.calculateSummary(items, tables);

        assertThat(dto.getCore()).containsEntry("R", 17)
            .containsEntry("L", 1.83)
            .containsEntry("EA", "4.5")
            .containsEntry("EBPer", "N/A")
            .containsEntry("D", "+1")
            .containsEntry("Adj D", "+1");

        assertThat(dto.getIdeation())
            .doesNotContainKey("R")
            .containsEntry("WSum6", 4);

        System.out.println(dto.getIdeation().get("a:p")); // {"left"=0, "right"=3}

        assertThat(dto.getAffect())
            .containsEntry("Afr", 0.7);

        System.out.println(dto.getAffect().get("FC:CF+C")); // {"left"=3, "right"=0}

        /*
            .containsEntry("XA%", 0.76)
            .containsEntry("WDA%", 0.75)
            .containsEntry("X-%", 0.24)
            .containsEntry("X+%", 0.41)
            .containsEntry("P", 4)
            .containsEntry("W:D:Dd", "5:11:1")
            .containsEntry("GHR:PHR", "2:1")
            .containsEntry("Iso Index", 0.18)
            .containsEntry("3r+(2)/R", 0.41)
            .containsEntry("Zest", "20.5")
            .containsEntry("Zd", "-5")
        assertThat(dto.getSpecialIndices())
            .containsEntry("PTI", 0)
            .containsEntry("DEPI", "2")
            .containsEntry("CDI", "4 (해당)")
            .containsEntry("S-CON", "3")
            .containsEntry("HVI", "해당 없음")
            .containsEntry("OBS", "해당 없음");
         */

        System.out.println("[특수점수]");
        System.out.println(dto.getSpecialScores());
    }

    /**
     * 워크북 예시 프로토콜(19세, R=17). 혼합반응과 특수점수가 많다.
     * 책의 예시라 부호와 기대값은 private-data/samples/workbook-sample.json에 두고, 없으면 건너뛴다.
     */
    @Test
    void workbookSample() throws Exception {
        Path p = Path.of("../private-data/samples/workbook-sample.json");
        assumeTrue(Files.exists(p), "workbook-sample.json 없음");
        JsonNode sample = JsonMapper.builder().build().readTree(Files.readString(p));
        List<Item> items = new ArrayList<>();
        for (JsonNode it : sample.path("items")) {
            items.add(new Item(it.get(0).asString(), it.get(1).asString()));
        }
        Map<String, Object> v = flatten(calc.calculateSummary(items, tables));
        for (Map.Entry<String, JsonNode> e : sample.path("expected").properties()) {
            JsonNode want = e.getValue();
            Object expected = want.isString() ? want.asString() : want.isInt() ? (Object) want.asInt() : want.asDouble();
            assertThat(v).as(e.getKey()).containsEntry(e.getKey(), expected);
        }
    }

    /** 섹션별로 나뉜 DTO 를 기존 기대값 형식("a:p" = "0:3", "CDI" = "4 (해당)")으로 펼친다. */
    private static Map<String, Object> flatten(ExamSummaryDto dto) {
        Map<String, Object> flat = new HashMap<>();
        // 같은 키(D, S 등)가 여러 섹션에 있으면 뒤에 넣은 값을 쓰므로 core 를 마지막에 넣는다.
        for (Map<String, Object> section : List.of(dto.getLocation(), dto.getSpecialScores(), dto.getIdeation(),
            dto.getAffect(), dto.getMediation(), dto.getProcessing(), dto.getInterpersonal(),
            dto.getSelfPerception(), dto.getCore())) {
            section.forEach((k, v) -> flat.put(k,
                v instanceof Map<?, ?> m && m.containsKey("left") ? m.get("left") + ":" + m.get("right") : v));
        }
        dto.getSpecialIndices().forEach((k, v) -> {
            Map<?, ?> index = (Map<?, ?>) v;
            boolean positive = Boolean.TRUE.equals(index.get("positive"));
            Object score = index.get("score");
            if (score == null) flat.put(k, positive ? "해당" : "해당 없음");
            else flat.put(k, k.equals("PTI") ? score : score + (positive ? " (해당)" : ""));
        });
        // 이름이 바뀐 키
        flat.put("Zest", flat.get("ZEst"));
        flat.put("Isol Index", flat.get("Iso Index"));
        return flat;
    }
}
