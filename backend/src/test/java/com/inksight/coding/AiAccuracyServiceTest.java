package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 관리자 AI 정확도 계산: 반응마다 마지막 줄, 수락률, 항목별 수정, 자주 고친 방향 */
class AiAccuracyServiceTest {

    private static AiFeedback row(long id, long codingId, long user, int card, String ai, String fin, double conf,
                                  int minute) {
        AiFeedback f = new AiFeedback();
        f.setId(id);
        f.setExamId(1L);
        f.setCodingId(codingId);
        f.setUserId(user);
        f.setCardNo(card);
        f.setResponseNo((int) codingId);
        f.setAiCode(ai);
        f.setCode(fin);
        f.setModified(ai == null || !ai.equals(fin));
        f.setConfidence(conf);
        f.setAiModel("claude-sonnet-5-5");
        f.setPromptVersion("1");
        f.setCreatedAt(LocalDateTime.of(2027, 1, 2, 10, minute));
        return f;
    }

    @Test
    void countsRowsAsGiven() {
        AiFeedbackRepository repo = mock(AiFeedbackRepository.class);
        when(repo.latestSlim(any(), any())).thenReturn(List.of(
                row(1, 11, 1, 2, "Do Fo A", "Do FCo A", 0.9, 0),
                row(2, 12, 1, 3, "D+ Mao (2) H P", "D+ Mao (2) H P", 0.8, 1),
                row(4, 21, 2, 2, "Do Fo A", "Do Fo A", 0.6, 3),   // 다시 고쳐서 수락으로 바뀐 마지막 줄
                row(5, 22, 2, 5, null, "Wo Fo A P", 0.0, 4)));       // AI 제안 없음

        AiAccuracyService.Stats s = new AiAccuracyService(repo).stats(null, null, null, null);

        assertThat(s.total()).isEqualTo(4);
        assertThat(s.accepted().total()).isEqualTo(3);
        assertThat(s.accepted().count()).isEqualTo(2);
        assertThat(s.noSuggestion().count()).isEqualTo(1);
        assertThat(s.fieldAccuracy().get(0).label()).isEqualTo("결정인"); // 가장 낮은 칸이 맨 앞
        assertThat(s.fieldAccuracy().get(0).count()).isEqualTo(2);
        assertThat(s.directions()).hasSize(1);
        assertThat(s.directions().get(0).ai()).isEqualTo("F");
        assertThat(s.directions().get(0).fin()).isEqualTo("FC");
        assertThat(s.cards().get(0).label()).isEqualTo("카드 II");
    }

    @Test
    void modelFilterAppliesAfterPickingLastRow() {
        AiFeedbackRepository repo = mock(AiFeedbackRepository.class);
        AiFeedback again = row(2, 11, 1, 2, "Do Fo A", "Do Fo A", 0.9, 1);
        again.setAiModel("other-model");
        when(repo.latest(any(), any())).thenReturn(List.of(again));

        // 마지막 줄이 다른 모델이므로 옛 모델로 거르면 한 건도 남지 않는다(옛 줄은 DB가 이미 뺀 상태)
        assertThat(new AiAccuracyService(repo).latest(null, null, "claude-sonnet-5-5", null)).isEmpty();
        assertThat(new AiAccuracyService(repo).latest(null, null, "other-model", null)).hasSize(1);
    }

    @Test
    void changesListsOnlyEditedResponsesNewestFirstWithEachField() {
        AiFeedbackRepository repo = mock(AiFeedbackRepository.class);
        when(repo.latestSlim(any(), any())).thenReturn(List.of(
                row(1, 11, 1, 2, "Do Fo A", "Do FCo A", 0.9, 0),
                row(2, 12, 1, 3, "Do Fo A", "Do Fo A", 0.8, 1),       // 안 고침
                row(3, 13, 2, 4, "Do Fo A", "Do F- Ad", 0.5, 2),
                row(4, 14, 2, 5, null, "Wo Fo A P", 0.0, 3)));       // AI 제안 없음
        AiAccuracyService service = new AiAccuracyService(repo);

        var all = service.changes(null, null, null, null, null, 0, 20);

        assertThat(all.totalItems()).isEqualTo(2);
        assertThat(all.items()).extracting(AiAccuracyService.Change::id).containsExactly(3L, 1L);
        assertThat(all.items().get(1).card()).isEqualTo("카드 II");
        assertThat(all.items().get(1).diffs()).containsExactly(new AiAccuracyService.Diff("결정인", "F", "FC"));
        assertThat(service.changes(null, null, null, null, "형태질", 0, 20).items())
                .extracting(AiAccuracyService.Change::id).containsExactly(3L);
        assertThat(service.changes(null, null, null, null, null, 1, 1).items())
                .extracting(AiAccuracyService.Change::id).containsExactly(1L);
        assertThat(service.changes(null, null, null, null, null, 9, 20).items()).isEmpty();
    }

    @Test
    void cellAccuracyCountsUntouchedFieldsOutOfTen() {
        AiFeedbackRepository repo = mock(AiFeedbackRepository.class);
        AiFeedback day2 = row(3, 13, 1, 4, "Do Fo A", "Do F- Ad", 0.5, 0);   // 형태질·반응내용 2칸 고침
        day2.setCreatedAt(LocalDateTime.of(2027, 1, 3, 9, 0));
        AiFeedback v2 = row(4, 14, 1, 1, "Wo Fo A P 1.0", "Wo Fo A P 1.0", 0.9, 0);
        v2.setPromptVersion("2");
        v2.setCreatedAt(LocalDateTime.of(2027, 1, 3, 9, 1));
        when(repo.latestSlim(any(), any())).thenReturn(List.of(
                row(1, 11, 1, 2, "Do Fo A", "Do FCo A", 0.9, 0),              // 결정인 1칸 고침
                row(2, 12, 1, 3, "D+ Mao (2) H P", "D+ Mao (2) H P", 0.8, 1), // 그대로
                day2, v2,
                row(5, 15, 1, 5, null, "Wo Fo A P", 0.0, 2)));                // AI 제안 없음 → 빼고 셈

        AiAccuracyService.Stats s = new AiAccuracyService(repo).stats(null, null, null, null);

        // AI 제안 있는 반응 4개 × 10칸 = 40칸, 고친 칸 3 → 37/40
        assertThat(s.cellAccuracy().total()).isEqualTo(40);
        assertThat(s.cellAccuracy().count()).isEqualTo(37);
        assertThat(s.cellAccuracy().rate()).isEqualTo(0.925);
        assertThat(s.trendUnit()).isEqualTo("day");
        assertThat(s.trend()).extracting(AiAccuracyService.Point::date).containsExactly("2027-01-02", "2027-01-03");
        assertThat(s.trend().get(0).kept()).isEqualTo(19);
        assertThat(s.trend().get(1).kept()).isEqualTo(18);
        assertThat(s.versionCells().get(0).label()).isEqualTo("claude-sonnet-5-5 / v1");
        assertThat(s.versionCells().get(0).count()).isEqualTo(27);
        assertThat(s.fieldAccuracy()).hasSize(10);
        assertThat(s.fieldAccuracy().stream().filter(r -> r.label().equals("형태질")).findFirst().orElseThrow().count())
                .isEqualTo(3);
    }

    @Test
    void longPeriodTrendUsesMondayWeeks() {
        AiFeedback a = row(1, 11, 1, 1, "Wo Fo A", "Wo Fo A", 0.9, 0);
        a.setCreatedAt(LocalDateTime.of(2027, 1, 6, 10, 0));    // 수요일 → 1월 4일 주
        AiFeedback b = row(2, 12, 1, 1, "Wo Fo A", "Wo Fo A", 0.9, 0);
        b.setCreatedAt(LocalDateTime.of(2027, 3, 31, 10, 0));   // 84일 뒤
        List<AiFeedback> rows = List.of(a, b);
        assertThat(AiAccuracyService.trendUnit(rows)).isEqualTo("week");
        assertThat(AiAccuracyService.trend(rows, "week").get(0).date()).isEqualTo("2027-01-04");
    }

    @Test
    void unreadableCodeCountsAsAllTenChanged() {
        AiFeedback f = row(1, 11, 1, 1, "Wo Fo A", "??? 엉뚱", 0.9, 0);
        assertThat(AiAccuracyService.changedFields(f)).isEqualTo(10);
    }

    @Test
    void diffIgnoresProgramSpecialsAndContentOrder() {
        assertThat(AiAccuracyService.diff("Do Mpo H,Cg GHR", "Do Mpo Cg,H")).isEmpty();
        assertThat(AiAccuracyService.diff("Do Fo A", "Do F- A").get(0)[0]).isEqualTo("fq");
    }
}
