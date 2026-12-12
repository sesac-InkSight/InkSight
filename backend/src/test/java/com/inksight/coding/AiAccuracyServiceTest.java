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
        f.setPromptVersion(1);
        f.setCreatedAt(LocalDateTime.of(2027, 1, 2, 10, minute));
        return f;
    }

    @Test
    void countsLastRowPerResponse() {
        AiFeedbackRepository repo = mock(AiFeedbackRepository.class);
        when(repo.findByCreatedAtBetweenOrderByCreatedAtAscIdAsc(any(), any())).thenReturn(List.of(
                row(1, 11, 1, 2, "Do Fo A", "Do FCo A", 0.9, 0),
                row(2, 12, 1, 3, "D+ Mao (2) H P", "D+ Mao (2) H P", 0.8, 1),
                row(3, 21, 2, 2, "Do Fo A", "Do FCo A", 0.6, 2),
                row(4, 21, 2, 2, "Do Fo A", "Do Fo A", 0.6, 3),   // 다시 고쳐서 수락으로 바뀜(마지막 줄)
                row(5, 22, 2, 5, null, "Wo Fo A P", 0.0, 4)));       // AI 제안 없음

        AiAccuracyService.Stats s = new AiAccuracyService(repo).stats(null, null, null, null);

        assertThat(s.total()).isEqualTo(4);
        assertThat(s.accepted().total()).isEqualTo(3);
        assertThat(s.accepted().count()).isEqualTo(2);
        assertThat(s.noSuggestion().count()).isEqualTo(1);
        assertThat(s.fields().get(0).label()).isEqualTo("결정인");
        assertThat(s.fields().get(0).count()).isEqualTo(1);
        assertThat(s.directions()).hasSize(1);
        assertThat(s.directions().get(0).ai()).isEqualTo("F");
        assertThat(s.directions().get(0).fin()).isEqualTo("FC");
        assertThat(s.cards().get(0).label()).isEqualTo("카드 II");
    }

    @Test
    void diffIgnoresProgramSpecialsAndContentOrder() {
        assertThat(AiAccuracyService.diff("Do Mpo H,Cg GHR", "Do Mpo Cg,H")).isEmpty();
        assertThat(AiAccuracyService.diff("Do Fo A", "Do F- A").get(0)[0]).isEqualTo("fq");
    }
}
