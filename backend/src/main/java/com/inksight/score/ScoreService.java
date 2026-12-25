package com.inksight.score;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 구조적 요약 단계. 계산은 {@link StructuralSummaryCalculator}(프로그램)가 하고 AI는 쓰지 않는다. */
@Service
public class ScoreService {
    public static final String STALE = "다른 탭이나 화면에서 점수가 바뀌었습니다. 새로 고쳐 확인한 뒤 다시 눌러 주세요.";
    private final StructuralSummaryCalculator calculator;
    private final ExamService exams;
    private final ExamSummaryRepository summaryRepository;
    private final ExamFileRepository examRepository;

    public ScoreService(StructuralSummaryCalculator calculator, ExamService exams, ExamSummaryRepository summaryRepository, ExamFileRepository examRepository) {
        this.calculator = calculator;
        this.exams = exams;
        this.summaryRepository = summaryRepository;
        this.examRepository = examRepository;
    }

    @Transactional
    public ExamSummaryDto calculate(ExamDocument doc) {
        ExamSummaryDto dto = calculator.calculate(doc.getResponses().stream()
                .map(r -> new StructuralSummaryCalculator.Item(r.getCard(), r.getCoding().getCode())).toList());

        ExamFile exam = examRepository.findById(doc.getId()).orElse(null);
        if(exam == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "요약표를 생성하려는 검사가 존재하지 않습니다.");
        }

        ExamSummary summary = summaryRepository.findByExamId(doc.getId());
        if(summary == null) {
            summary = dto.toEntity();
            summary.setExam(exam);
            summary = summaryRepository.save(summary);
        } else {
            ExamSummary newSummary = dto.toEntity();
            summary.update(newSummary.getLocation(), newSummary.getFq(), newSummary.getDeterminants()
                , newSummary.getContents(), newSummary.getApproach(), newSummary.getSpecialScores()
                , newSummary.getCore(), newSummary.getIdeation(), newSummary.getAffect(), newSummary.getMediation()
                , newSummary.getProcessing(), newSummary.getInterpersonal(), newSummary.getSelfPerception()
                , newSummary.getSpecialIndices(), newSummary.getNote());
        }
        dto.setSummaryId(summary.getId());
        dto.setExamId(doc.getId());

        return dto;
    }

    /** 화면이 본 점수의 번호를 확인하지 않고 저장한다. */
    @Transactional
    public ExamDocument saveOverrides(long examId, ExamSummaryDto overrides) {
        return saveOverrides(examId, overrides, null);
    }

    /** 임상심리사가 고친 값을 저장한다. seen은 화면이 본 점수의 번호(검사의 recordVersion)다. */
    @Transactional
    public ExamDocument saveOverrides(long examId, ExamSummaryDto overrides, Long seen) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.SUMMARY || doc.getSummary() == null) {
            throw ApiException.conflict("구조적 요약 단계에서만 값을 고칠 수 있습니다.");
        }
        if (seen != null) {
            // 그사이 점수가 바뀌었으면 덮지 않는다. 확인과 번호 올리기가 한 번의 UPDATE라 동시에 와도 하나만 통과한다
            if (!exams.claimRecordVersion(examId, seen)) {
                throw ApiException.conflict(ScoreService.STALE);
            }
            doc.setRecordVersion(seen + 1);
        }
        ExamSummary summary = summaryRepository.findByExamId(examId);
        if(summary == null) throw new ApiException(HttpStatus.NOT_FOUND, "수정하려는 요약표가 존재하지 않습니다.");

        ExamSummaryDto dto = ExamSummaryDto.from(summary);
        if(doc.getSummary() != null) dto.setConfirmed(doc.getSummary().isConfirmed());
        dto.update(overrides);

        if(dto.getNote() == null && doc.getSummary() != null) {
            dto.setNote(doc.getSummary().getNote());
        }

        ExamSummary newSummary = dto.toEntity();
        summary.update(newSummary.getLocation(), newSummary.getFq(), newSummary.getDeterminants()
            , newSummary.getContents(), newSummary.getApproach(), newSummary.getSpecialScores()
            , newSummary.getCore(), newSummary.getIdeation(), newSummary.getAffect(), newSummary.getMediation()
            , newSummary.getProcessing(), newSummary.getInterpersonal(), newSummary.getSelfPerception()
            , newSummary.getSpecialIndices(), newSummary.getNote());

        doc.setSummary(dto);
        exams.save(doc);
        return doc;
    }
}
