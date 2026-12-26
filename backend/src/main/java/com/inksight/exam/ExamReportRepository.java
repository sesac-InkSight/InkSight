package com.inksight.exam;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * 검사별 보고서 DB 접근 인터페이스 (#97).
 */
public interface ExamReportRepository extends JpaRepository<ExamReport, Long> {

    Optional<ExamReport> findByExamId(Long examId);

    void deleteByExamId(Long examId);
}