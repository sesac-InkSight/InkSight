package com.inksight.report;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDocument.Report;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ReportService {
    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    private final ExamService exams;
    private final ReportAi ai;

    public ReportService(ExamService exams, ReportAi ai) {
        this.exams = exams;
        this.ai = ai;
    }

    /** 구조적 요약 값(고친 값 반영) */
    public static Map<String, Object> effectiveSummary(ExamDocument doc) {
        Map<String, Object> m = new LinkedHashMap<>(doc.getSummary().getValues());
        m.putAll(doc.getSummary().getOverrides());
        return m;
    }

    /** [점수 확정]: 구조적 요약을 확정하고 AI 보고서 초안을 만든다. */
    public ExamDocument confirmSummary(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.SUMMARY || doc.getSummary() == null) {
            throw ApiException.conflict("구조적 요약 단계가 아닙니다.");
        }
        ReportAi.Draft draft;
        try {
            draft = ai.draft(effectiveSummary(doc));
        } catch (RuntimeException e) {
            log.warn("보고서 초안 생성 실패", e);
            throw ApiException.conflict("분석하지 못했습니다. 잠시 후 다시 시도해 주세요.");
        }
        doc.getSummary().setConfirmed(true);
        Report report = new Report();
        report.setAiDraft(draft.text());
        report.setText(draft.text());
        report.setBasis(draft.basis());
        report.setAiModel(ai.modelName());
        doc.setReport(report);
        doc.setState(ExamState.REPORT);
        exams.save(doc);
        return doc;
    }

    /** 보고서 글 저장(자동 저장). 부호와 점수는 이 단계에서 바꾸지 않는다. */
    public ExamDocument saveText(long examId, String text) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.REPORT || doc.getReport() == null) {
            throw ApiException.conflict("보고서 작성 단계가 아닙니다.");
        }
        doc.getReport().setText(text == null ? "" : text);
        exams.save(doc);
        return doc;
    }

    /** [보고서 확정]: 작성 완료. 이후 내려받을 수 있다. */
    public ExamDocument confirm(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.REPORT || doc.getReport() == null) {
            throw ApiException.conflict("보고서 작성 단계가 아닙니다.");
        }
        if (doc.getReport().getText() == null || doc.getReport().getText().isBlank()) {
            throw ApiException.badRequest("보고서 내용이 비어 있습니다.");
        }
        doc.getReport().setConfirmed(true);
        doc.setState(ExamState.COMPLETE);
        exams.save(doc);
        return doc;
    }

    /** 작성 완료를 취소하고 보고서를 다시 고친다. */
    public ExamDocument reopen(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.COMPLETE) {
            return doc;
        }
        doc.getReport().setConfirmed(false);
        doc.setState(ExamState.REPORT);
        exams.save(doc);
        return doc;
    }

    /** 구조적 요약으로 되돌린다(점수를 다시 고칠 때). */
    public ExamDocument backToSummary(long examId) {
        ExamDocument doc = exams.get(examId);
        if (!doc.getState().atLeast(ExamState.REPORT)) {
            return doc;
        }
        doc.getSummary().setConfirmed(false);
        doc.setState(ExamState.SUMMARY);
        exams.save(doc);
        return doc;
    }

    public ExamDocument completed(long examId) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.COMPLETE) {
            throw ApiException.conflict("작성 완료된 검사만 내려받을 수 있습니다.");
        }
        return doc;
    }
}
