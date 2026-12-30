package com.inksight.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.inksight.exam.ExamDocument;
import com.inksight.score.ExamSummaryDto;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 내려받는 결과지의 구조적 요약은 저장된 순서와 상관없이 화면(SummarySection)의 순서를 따른다 */
class SummaryOrderTest {
    private static Map<String, Object> stored(String... keys) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : keys) {
            m.put(k, 0);
        }
        return m;
    }

    private static List<?> keys(Map<String, Object> summary, String section) {
        return List.copyOf(((Map<?, ?>) summary.get(section)).keySet());
    }

    @Test
    void itemsFollowScreenOrderEvenWhenStoredShuffled() {
        ExamSummaryDto s = new ExamSummaryDto();
        s.setIdeation(stored("2AB+Art+Ay", "M-", "MOR", "Ma:Mp", "WSum6", "Mnone", "a:p", "Lv2", "Sum6"));
        s.setSpecialIndices(stored("OBS", "새 지표", "PTI", "DEPI", "CDI", "HVI", "S-CON"));
        s.setLocation(stored("Zf", "W", "D"));
        ExamDocument doc = new ExamDocument();
        doc.setSummary(s);

        Map<String, Object> out = ReportService.effectiveSummary(doc);

        assertEquals(List.of("a:p", "Ma:Mp", "2AB+Art+Ay", "MOR", "Sum6", "Lv2", "WSum6", "M-", "Mnone"), keys(out, "ideation"));
        // 순서를 모르는 항목은 버리지 않고 뒤에 둔다
        assertEquals(List.of("PTI", "DEPI", "CDI", "S-CON", "HVI", "OBS", "새 지표"), keys(out, "specialIndices"));
        // 순서를 정해 두지 않은 영역은 저장된 그대로
        assertEquals(List.of("Zf", "W", "D"), keys(out, "location"));
    }
}
