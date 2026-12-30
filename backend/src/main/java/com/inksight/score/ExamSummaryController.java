package com.inksight.score;

import com.inksight.exam.ExamDocument;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/exams/{id}")
public class ExamSummaryController {
    private final ScoreService scores;

    public ExamSummaryController(ScoreService scores) {
        this.scores = scores;
    }

    /** 구조적 요약 값 고치기 */
    @PutMapping("/summary")
    public ExamDocument saveSummary(@PathVariable("id") long examId, @RequestParam(required = false) Long recordVersion,
                                    @RequestBody ExamSummaryDto overrides) {
        return scores.saveOverrides(examId, overrides, recordVersion);
    }

    /** 직접 고친 값을 모두 계산값으로 되돌리기 */
    @PostMapping("/summary/reset")
    public ExamDocument resetSummary(@PathVariable("id") long examId,
                                     @RequestParam(required = false) Long recordVersion) {
        return scores.resetSummary(examId, recordVersion);
    }
}
