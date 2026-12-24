package com.inksight.coding;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 결과지 분석 화면(부호 검토·구조적 요약·보고서)을 채울 검사 한 건 */
@RestController
public class AnalysisController {
    private final ExamService exams;

    public AnalysisController(ExamService exams) {
        this.exams = exams;
    }

    @GetMapping("/api/analysis")
    public ExamDocument get(@RequestParam long examId) {
        exams.requireOwned(examId);
        return exams.get(examId);
    }
}
