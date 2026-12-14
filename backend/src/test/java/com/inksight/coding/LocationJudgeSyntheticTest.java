package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.refdata.ReferenceData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 영역 판정 점검(12-12): 영역 지도의 각 영역에 검사자가 그릴 법한 가상 동그라미를 만들어, 판정이 그 영역을 돌려주는지 본다.
 *
 * <p>사람이 실제로 그린 표시가 아니므로 "정확도"가 아니라 판정 코드와 기준값 4개(INSIDE_MIN 등)의 점검이다.
 * 결과는 build/reports/location-synthetic.txt에 쓴다. 기준값을 바꿀 때 전후를 비교하려고 둔다.
 */
class LocationJudgeSyntheticTest {

    private final ReferenceData ref = new ReferenceData(new AppProperties(null, "../private-data", null, null, null));
    private final LocationJudge judge = new LocationJudge(ref);

    private static final String[] CARDS = {"I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};

    /** 그리는 모양: 이름, 반지름 배율, 중심 이동(영역 폭 대비) */
    private record Style(String name, double scale, double shift) {}

    private static final List<Style> STYLES = List.of(
            new Style("영역에 맞춰 그림", 1.0, 0),
            new Style("작게 안쪽에 그림", 0.6, 0),
            new Style("넉넉하게 그림", 1.3, 0),
            new Style("조금 비껴 그림", 1.0, 0.15));

    private static ExamDocument.Mark mark(int order, List<double[]> poly, Style st) {
        double minX = 1, minY = 1, maxX = 0, maxY = 0;
        for (double[] p : poly) {
            minX = Math.min(minX, p[0]);
            maxX = Math.max(maxX, p[0]);
            minY = Math.min(minY, p[1]);
            maxY = Math.max(maxY, p[1]);
        }
        ExamDocument.Mark m = new ExamDocument.Mark();
        m.setOrder(order);
        m.setCenterX((minX + maxX) / 2 + st.shift() * (maxX - minX));
        m.setCenterY((minY + maxY) / 2);
        m.setRadiusX((maxX - minX) / 2 * st.scale());
        m.setRadiusY((maxY - minY) / 2 * st.scale());
        return m;
    }

    @Test
    void syntheticMarksReport() throws IOException {
        Map<String, int[]> tally = new LinkedHashMap<>();
        List<String> fails = new ArrayList<>();
        int areaCount = 0;
        for (String card : CARDS) {
            for (ReferenceData.Area a : ref.areas(card)) {
                if ("S".equals(a.kind())) {
                    continue;
                }
                areaCount++;
                for (Style st : STYLES) {
                    // 대칭으로 두 조각인 영역은 검사자가 양쪽을 다 짚는 경우로 본다(조각마다 동그라미 하나)
                    List<ExamDocument.Mark> marks = new ArrayList<>();
                    for (List<double[]> poly : a.polygons()) {
                        marks.add(mark(marks.size() + 1, poly, st));
                    }
                    LocationJudge.Result r = judge.judge(card, false, marks);
                    String want = a.kind().equals("Dd") ? "Dd" : "D";
                    boolean ok = want.equals(r.location()) && r.areaCodes().contains(a.code());
                    int[] t = tally.computeIfAbsent(st.name(), k -> new int[2]);
                    t[0] += ok ? 1 : 0;
                    t[1]++;
                    if (!ok) {
                        fails.add(String.format("%s %s(%s) [%s] → %s %s %s", card, a.code(), a.kind(), st.name(),
                                r.location() == null ? "확인 필요" : r.location(), r.areaCodes(), r.notes()));
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder("영역 판정 가상 표시 점검 (영역 " + areaCount + "개)\n");
        tally.forEach((k, v) -> sb.append(String.format("- %s: %d/%d 맞음%n", k, v[0], v[1])));
        sb.append("\n틀린 경우\n");
        fails.forEach(f -> sb.append("- ").append(f).append('\n'));
        Path out = Path.of("build/reports/location-synthetic.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, sb.toString());
        System.out.println(sb);
        assertThat(areaCount).isPositive();
    }
}
