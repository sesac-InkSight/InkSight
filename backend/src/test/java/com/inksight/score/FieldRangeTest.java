package com.inksight.score;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.inksight.common.ApiException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 구조적 요약에서 직접 고치는 값은 있을 수 있는 범위만 받는다. */
class FieldRangeTest {
    @Test
    void impossibleValuesAreRejected() {
        for (var bad : List.of(
                List.of("core", "R", "-5"), List.of("core", "Adj es", "-1"), List.of("core", "L", "-0.5"),
                List.of("core", "EBPer", "-2"), List.of("affect", "Afr", "-0.1"),
                List.of("mediation", "XA%", "85"), List.of("mediation", "WDA%", "1.01"),
                List.of("mediation", "X-%", "-0.1"), List.of("mediation", "X+%", "2"), List.of("mediation", "Xu%", "2"))) {
            assertThrows(ApiException.class, () -> save(bad.get(0), bad.get(1), bad.get(2)),
                    bad.get(1) + " = " + bad.get(2));
        }
    }

    @Test
    void possibleValuesAreAccepted() {
        for (var good : List.of(
                List.of("core", "R", "0"), List.of("core", "D", "-2"), List.of("core", "Adj D", "-1"),
                List.of("core", "EBPer", "N/A"), List.of("processing", "Zd", "-3.5"),
                List.of("mediation", "XA%", "0"), List.of("mediation", "XA%", "1"),
                List.of("affect", "Afr", "1.4"), List.of("interpersonal", "Iso Index", "1.2"),
                List.of("selfPerception", "3r+(2)/R", "1.5"))) {
            assertDoesNotThrow(() -> save(good.get(0), good.get(1), good.get(2)), good.get(1) + " = " + good.get(2));
        }
    }

    private static void save(String section, String key, String value) {
        var stored = new ExamSummaryDto();
        stored.sections().get(section).put(key, "0");
        var overrides = new ExamSummaryDto();
        overrides.sections().get(section).put(key, value);
        stored.update(overrides);
    }
}
