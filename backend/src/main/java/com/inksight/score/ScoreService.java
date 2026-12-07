package com.inksight.score;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Summary;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 구조적 요약 단계. 계산은 {@link StructuralSummaryCalculator}(프로그램)가 하고 AI는 쓰지 않는다. */
@Service
public class ScoreService {
    private final StructuralSummaryCalculator calculator;
    private final ExamService exams;

    public ScoreService(StructuralSummaryCalculator calculator, ExamService exams) {
        this.calculator = calculator;
        this.exams = exams;
    }

    public Summary calculate(ExamDocument doc) {
        return calculator.calculate(doc.getResponses().stream()
                .map(r -> new StructuralSummaryCalculator.Item(r.getCard(), r.getCoding().getCode())).toList());
    }

    /** 임상심리사가 고친 값을 저장한다. */
    public ExamDocument saveOverrides(long examId, Map<String, Object> overrides) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.SUMMARY || doc.getSummary() == null) {
            throw ApiException.conflict("구조적 요약 단계에서만 값을 고칠 수 있습니다.");
        }
        doc.getSummary().getOverrides().clear();
        overrides.forEach((k, v) -> {
            if (doc.getSummary().getValues().containsKey(k) && v != null && !String.valueOf(v).isBlank()) {
                doc.getSummary().getOverrides().put(k, v);
            }
        });
        exams.save(doc);
        return doc;
    }
}
