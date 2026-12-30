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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
        ExamSummaryDto dto = calculator.calculate(items(doc));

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
        claim(doc, seen); // 그사이 점수가 바뀌었으면 덮지 않는다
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

        dto.setOverridden(overriddenCells(calculator.calculate(items(doc)), dto));
        doc.setSummary(dto);
        exams.save(doc);
        return doc;
    }

    /** 직접 고친 값을 모두 버리고 부호로 다시 계산한다. */
    @Transactional
    public ExamDocument resetSummary(long examId, Long seen) {
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.SUMMARY) {
            throw ApiException.conflict("구조적 요약 단계에서만 값을 고칠 수 있습니다.");
        }
        claim(doc, seen);
        doc.setSummary(calculate(doc));
        exams.save(doc);
        return doc;
    }

    /** 화면이 본 번호(seen)가 있으면, 그사이 점수가 바뀌지 않았을 때만 번호를 올린다. */
    private void claim(ExamDocument doc, Long seen) {
        if (seen == null) {
            return;
        }
        // 확인과 번호 올리기가 한 번의 UPDATE라 동시에 와도 하나만 통과한다
        if (!exams.claimRecordVersion(doc.getId(), seen)) {
            throw ApiException.conflict(STALE);
        }
        doc.setRecordVersion(seen + 1);
    }

    private static List<StructuralSummaryCalculator.Item> items(ExamDocument doc) {
        return doc.getResponses().stream()
                .map(r -> new StructuralSummaryCalculator.Item(r.getCard(), r.getCoding().getCode())).toList();
    }

    /** 고칠 수 있는 칸 가운데 계산값과 다른 것. 0과 0.0, "+1.5"와 1.5는 같은 값으로 본다 */
    private static List<String> overriddenCells(ExamSummaryDto calculated, ExamSummaryDto current) {
        List<String> cells = new ArrayList<>();
        current.sections().forEach((section, values) -> {
            if (SummarySchema.isEditable(section)) {
                values.forEach((key, value) -> {
                    if (!comparable(value).equals(comparable(calculated.sections().get(section).get(key)))) {
                        cells.add(section + "." + key);
                    }
                });
            }
        });
        Collections.sort(cells);
        return cells;
    }

    private static Object comparable(Object v) {
        if (v instanceof Map<?, ?> map) {
            Map<Object, Object> out = new HashMap<>();
            map.forEach((k, x) -> out.put(k, comparable(x)));
            return out;
        }
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(v.toString().trim()).stripTrailingZeros();
            } catch (NumberFormatException e) {
                return v;
            }
        }
        return String.valueOf(v);
    }
}
