package com.inksight.report;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI 보고서 품질 평가 (#97). 요청할 때만 평가하며, 보고서를 만들거나 고칠 때 자동으로 부르지 않는다 */
@RestController
@RequestMapping("/api/exams/{id}/report/judge")
public class ReportJudgeController {
    private final ReportJudgeService judges;

    public ReportJudgeController(ReportJudgeService judges) {
        this.judges = judges;
    }

    /**
     * AI 원본 초안을 평가하고 이력에 남긴다. 평가가 실패해도 이력이 남으면 200이고 succeeded가 false다.
     * 이력이 남지 않으면 200이 아니다: 요청 오류 400, 권한 401·403, 없는 검사 404, 충돌·평가 불가 409, 저장 실패 500
     */
    @PostMapping
    public ReportJudgeService.RunResult evaluate(@PathVariable long id) {
        return judges.evaluate(id);
    }

    /** 지금 보고서의 평가 이력. 최근 것부터 */
    @GetMapping
    public List<ReportJudgeService.HistoryItem> history(@PathVariable long id) {
        return judges.history(id);
    }
}
