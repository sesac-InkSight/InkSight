package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.refdata.ReferenceData;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 영역 판정: 검사자가 잉크 둘레를 넉넉하게 감싸 그려도(흰 바탕이 많이 들어가도) 영역을 정해야 한다.
 * 좌표는 가상 내담자 C-0201 반응 3(카드 III "사람 두 명이 마주보고 앉아 있어요")에 실제로 그린 표시다(12-12).
 */
class LocationJudgeTest {

    private final LocationJudge judge =
            new LocationJudge(new ReferenceData(new AppProperties(null, "../private-data", null, null, null)));

    private static List<ExamDocument.Mark> marks(double[]... es) {
        List<ExamDocument.Mark> out = new ArrayList<>();
        for (double[] e : es) {
            ExamDocument.Mark m = new ExamDocument.Mark();
            m.setOrder(out.size() + 1);
            m.setCenterX(e[0]);
            m.setCenterY(e[1]);
            m.setRadiusX(e[2]);
            m.setRadiusY(e[3]);
            out.add(m);
        }
        return out;
    }

    @Test
    void 사람마다_크게_감싼_동그라미는_D9() {
        // 동그라미 안의 절반쯤이 흰 바탕이다. 예전 규칙은 "D1와 D9에 걸쳐 있음"으로 판정을 포기했다
        LocationJudge.Result r = judge.judge("III", false, marks(
                new double[]{0.25, 0.5906, 0.1418, 0.3264},
                new double[]{0.75, 0.5906, 0.1418, 0.3264}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.areaCodes()).containsExactly("D9");
        assertThat(r.uncertain()).isFalse();
    }

    @Test
    void 사람을_위아래로_나눠_그려도_D9() {
        // 예전 규칙은 "D9의 작은 일부"와 "D1와 D5에 걸쳐 있음"으로 판정을 포기했다
        LocationJudge.Result r = judge.judge("III", false, marks(
                new double[]{0.2608, 0.478, 0.1006, 0.2448},
                new double[]{0.1764, 0.7953, 0.0963, 0.1813},
                new double[]{0.7392, 0.478, 0.0985, 0.2448},
                new double[]{0.8225, 0.7953, 0.0952, 0.1813}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.areaCodes()).containsExactly("D9");
        assertThat(r.uncertain()).isFalse();
    }

    @Test
    void 흰_바탕에만_그리면_영역을_정하지_못한다() {
        LocationJudge.Result r = judge.judge("III", false, marks(new double[]{0.5, 0.05, 0.03, 0.03}));
        assertThat(r.location()).isNull();
        assertThat(r.uncertain()).isTrue();
    }

    @Test
    void 합친_영역의_부분들을_짚으면_합친_영역으로_묶는다() {
        // 카드 VIII D8 = D4(위 회색) + D5(가운데 청회색). 두 부분을 따로 짚어도 D8
        LocationJudge.Result r = judge.judge("VIII", false, marks(
                new double[]{0.5, 0.2, 0.3, 0.17},
                new double[]{0.5, 0.44, 0.25, 0.13}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.areaCodes()).containsExactly("D8");
    }

    @Test
    void 좌우_조각과_가운데를_짚어도_합친_영역() {
        // 카드 X D10 = 좌우 초록 D4 + 그 위 가운데 D5
        LocationJudge.Result r = judge.judge("X", false, marks(
                new double[]{0.445, 0.865, 0.03, 0.1},
                new double[]{0.555, 0.865, 0.03, 0.1},
                new double[]{0.5, 0.74, 0.02, 0.04}));
        assertThat(r.areaCodes()).containsExactly("D10");
    }

    @Test
    void 큰_영역에_안_들어가는_조합은_묶지_않는다() {
        // 카드 VIII 반응 9: 양옆 동물(D1)이 아래 분홍·주황(D2)을 밟음 → D1, D2 그대로
        LocationJudge.Result r = judge.judge("VIII", false, marks(
                new double[]{0.1306, 0.5697, 0.1069, 0.2062},
                new double[]{0.8688, 0.5704, 0.1072, 0.2066},
                new double[]{0.4999, 0.7829, 0.2289, 0.1716}));
        assertThat(r.areaCodes()).containsExactlyInAnyOrder("D1", "D2");
    }

    @Test
    void 전체W에서_짚은_부분은_영역을_바꾸지_않고_흰_공간만_본다() {
        // 카드 II 악마: 전체(W)로 보고 입을 가운데 흰 공간에서 짚음 → W + S 후보, 영역 번호 없음
        LocationJudge.Result space = judge.judge("II", true, marks(new double[]{0.5, 0.55, 0.05, 0.08}));
        assertThat(space.location()).isEqualTo("W");
        assertThat(space.areaCodes()).isEmpty();
        assertThat(space.spaceCandidate()).isTrue();

        // 잉크 부분(왼쪽 검은 덩어리)만 짚으면 W이고 S 후보가 아님
        LocationJudge.Result ink = judge.judge("II", true, marks(new double[]{0.25, 0.5, 0.06, 0.08}));
        assertThat(ink.location()).isEqualTo("W");
        assertThat(ink.spaceCandidate()).isFalse();

        // 표시 없이 W만 누르면 그전처럼 S 후보로 두고 말로 정함
        assertThat(judge.judge("II", true, List.of()).spaceCandidate()).isTrue();
    }

    @Test
    void 대상_전체와_그_안의_부분을_함께_짚으면_대상_영역() {
        // 카드 I 바닷가재: 가운데 형체 전체(D4) + 집게(D1) + 꼬리(D3) + 눈(D4 안의 작은 점) → D4
        LocationJudge.Result r = judge.judge("I", false, marks(
                new double[]{0.5, 0.6, 0.12, 0.39},
                new double[]{0.44, 0.245, 0.02, 0.035},
                new double[]{0.56, 0.245, 0.02, 0.035},
                new double[]{0.5, 0.785, 0.06, 0.2},
                new double[]{0.475, 0.33, 0.018, 0.022},
                new double[]{0.525, 0.33, 0.018, 0.022}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.areaCodes()).containsExactly("D4");
    }

    @Test
    void W를_누르지_않아도_반점_전체를_감싸면_W() {
        LocationJudge.Result r = judge.judge("V", false, marks(new double[]{0.5, 0.5, 0.56, 0.56}));
        assertThat(r.location()).isEqualTo("W");
        assertThat(r.areaCodes()).isEmpty();
        // 반쪽만 감싸면 W가 아니다
        assertThat(judge.judge("V", false, marks(new double[]{0.25, 0.55, 0.25, 0.4})).location()).isNotEqualTo("W");
    }

    @Test
    void 흰_공간만_짚으면_그_흰_영역() {
        // 카드 II 가운데 흰 부분(DS5)만 → D + S 후보
        LocationJudge.Result r = judge.judge("II", false, marks(new double[]{0.5, 0.54, 0.1, 0.1}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.areaCodes()).containsExactly("DS5");
        assertThat(r.spaceCandidate()).isTrue();
        // 카드 I 흰 점 하나만 → Dd + 흰 영역 번호(눈 자리는 DdS26·DdS30이 겹친다)
        LocationJudge.Result eye = judge.judge("I", false, marks(new double[]{0.41, 0.45, 0.025, 0.04}));
        assertThat(eye.location()).isEqualTo("Dd");
        assertThat(eye.areaCodes()).singleElement().asString().startsWith("DdS");
    }

    @Test
    void 번호_없는_D_조합은_D로_두고_Dd99_가능성을_메모() {
        LocationJudge.Result r = judge.judge("VIII", false, marks(
                new double[]{0.1306, 0.5697, 0.1069, 0.2062},
                new double[]{0.4999, 0.7829, 0.2289, 0.1716}));
        assertThat(r.location()).isEqualTo("D");
        assertThat(r.notes()).anyMatch(n -> n.contains("Dd99"));
    }
}

