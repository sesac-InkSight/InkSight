package com.inksight.report;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.inksight.exam.ExamFile;
import com.inksight.score.ExamSummary;
import com.inksight.score.ExamSummaryDto;
import com.inksight.score.ExamSummaryRepository;
import java.util.function.LongFunction;

/**
 * ReportService가 DB(exam_summary)의 최종 요약표를 읽게 바뀐 뒤 보고서 단위 시험이 쓰는 도우미.
 * 실제 DB 대신 Mockito 저장소가 ExamSummaryDto → ExamSummary(JSON 문자열 칼럼) 변환을 그대로 거친 엔티티를 돌려준다.
 */
final class ReportSummaryTestSupport {
    private ReportSummaryTestSupport() {
    }

    /** 요약표 DTO를 DB 엔티티로 바꾼다(운영 코드의 toEntity 그대로 사용). */
    static ExamSummary entityOf(long examId, ExamSummaryDto dto) {
        ExamSummary e = dto.toEntity();
        ExamFile exam = new ExamFile();
        exam.setId(examId);
        e.setExam(exam);
        e.setId(1000L + examId);
        return e;
    }

    /**
     * findByExamId(id)를 부를 때마다 source(id)로 새 엔티티를 만들어 돌려주는 저장소.
     * source가 null을 돌려주면 "DB에 요약표 없음"이다.
     */
    static ExamSummaryRepository repositoryOf(LongFunction<ExamSummaryDto> source) {
        ExamSummaryRepository repo = mock(ExamSummaryRepository.class);
        when(repo.findByExamId(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            ExamSummaryDto dto = source.apply(id);
            return dto == null ? null : entityOf(id, dto);
        });
        return repo;
    }
}
