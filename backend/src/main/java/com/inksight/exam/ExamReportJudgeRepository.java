package com.inksight.exam;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExamReportJudgeRepository
        extends JpaRepository<ExamReportJudge, Long> {

    List<ExamReportJudge> findByReportIdOrderByCreatedAtDescIdDesc(
            Long reportId);
}