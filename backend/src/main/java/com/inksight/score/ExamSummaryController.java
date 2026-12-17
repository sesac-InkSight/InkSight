package com.inksight.score;

import com.inksight.exam.ExamDocument;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/summaries/{examId}")
public class ExamSummaryController {
    private final ScoreService scores;

    public ExamSummaryController(ScoreService scores) {
        this.scores = scores;
    }

    /** 구조적 요약 값 고치기 */
    @PutMapping("/summaries")
    public ExamDocument saveSummary(@PathVariable long examId, @RequestBody ExamSummaryDto overrides) {
        return scores.saveOverrides(examId, overrides);
    }
}
