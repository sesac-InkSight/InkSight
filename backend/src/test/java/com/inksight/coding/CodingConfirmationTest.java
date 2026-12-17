package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import com.inksight.refdata.ReferenceData;
import com.inksight.score.IndexEvaluator;
import com.inksight.score.StructuralSummaryCalculator;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CodingConfirmationTest {
    private final AppProperties props = new AppProperties(null, "../private-data", null, null, null);
    private final ReferenceData ref = new ReferenceData(props);
    private final ExamService exams = mock(ExamService.class);
    private final ExamDocument doc = new ExamDocument();
    private final ExamDocument.Coding coding = new ExamDocument.Coding();
    private final CodingService service = new CodingService(exams, null, null,
            new RuleChecker(ref, new LocationJudge(ref)), mock(AccuracyLog.class), null, props);

    @BeforeEach
    void setUp() {
        var response = new ExamDocument.Response();
        response.setId("r1");
        response.setCard("I");
        response.setCoding(coding);
        doc.setResponses(List.of(response));
        doc.setState(ExamState.ENCODING);
        coding.setLocation("D");
        coding.setAreaCodes(List.of("D1"));
        coding.setCode("Do Fo A");
        when(exams.get(1L)).thenReturn(doc);
    }

    @Test
    void incorrectContentAndZAreRejectedBeforeSaving() {
        assertThatThrownBy(() -> service.updateCode(1, "r1", "Do Fo Na,Bt,Ls"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.updateCode(1, "r1", "Wo Fo A 6.0"))
                .isInstanceOf(ApiException.class);
        assertThat(coding.isConfirmed()).isFalse();
        assertThat(coding.getCode()).isEqualTo("Do Fo A");
        verify(exams, never()).save(doc);
    }

    @Test
    void zIsRejectedBeforeSavingForVagueDevelopmentOrNoFormQuality() {
        assertThatThrownBy(() -> service.updateCode(1, "r1", "Wv Fo A 1.0"))
                .isInstanceOf(ApiException.class).hasMessageContaining("발달질 v에는 Z 점수를 주지 않습니다");
        assertThatThrownBy(() -> service.updateCode(1, "r1", "Wo Y A 1.0"))
                .isInstanceOf(ApiException.class).hasMessageContaining("형태가 없는 반응에는 Z 점수를 주지 않습니다");
        assertThat(coding.isConfirmed()).isFalse();
        assertThat(coding.getCode()).isEqualTo("Do Fo A");
        verify(exams, never()).save(doc);
    }

    @Test
    void manualCorrectionRecalculatesHumanCodeAndClearsOldLocationNumbers() {
        org.mockito.Mockito.doAnswer(call -> {
            assertThat(call.<ExamDocument>getArgument(0).getConfirmationNotice()).isNull();
            return null;
        }).when(exams).save(doc);
        ExamDocument saved = service.updateCode(1, "r1", "Wo Fo H 1.0 PHR");
        assertThat(coding.getAreaCodes()).isEmpty();
        assertThat(coding.getCode()).isEqualTo("Wo Fo H 1.0 GHR");
        assertThat(coding.isConfirmed()).isTrue();
        assertThat(saved.getConfirmationNotice()).contains("GHR로 보정했습니다");
        verify(exams).save(doc);

        var summary = new StructuralSummaryCalculator(ref, new IndexEvaluator())
                .calculate(List.of(new StructuralSummaryCalculator.Item("I", coding.getCode())));
        assertThat(summary.getValues()).containsEntry("GHR:PHR", "1:0");
    }

    @Test
    void acceptingAProposalReportsAnAutomaticallyAddedHumanCode() {
        coding.setCode("Do Fo H");

        ExamDocument saved = service.accept(1, "r1");

        assertThat(coding.getCode()).isEqualTo("Do Fo H GHR");
        assertThat(saved.getConfirmationNotice()).contains("GHR을 추가했습니다");
        verify(exams).save(doc);
    }

    @Test
    void acceptingAnAlreadyCorrectProposalOmitsTheNotice() {
        ExamDocument saved = service.accept(1, "r1");

        assertThat(saved.getConfirmationNotice()).isNull();
        verify(exams).save(doc);
    }
}
