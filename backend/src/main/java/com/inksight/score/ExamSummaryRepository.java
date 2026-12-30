package com.inksight.score;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ExamSummaryRepository extends JpaRepository<ExamSummary, Long> {
    ExamSummary findByExamId(Long examId);
}
