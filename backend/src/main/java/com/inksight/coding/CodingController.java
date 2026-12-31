package com.inksight.coding;

import com.inksight.exam.ExamDocument;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/exams/{id}")
public class CodingController {
    private final CodingService service;

    public CodingController(CodingService service) {
        this.service = service;
    }

    /** [결과지 분석] 시작. 오래 걸리므로 바로 202를 돌려주고, 진행은 GET /analysis/status로 확인한다. */
    @PostMapping("/analysis")
    public ResponseEntity<CodingService.AnalysisStatus> analyze(@PathVariable long id,
                                                                @RequestParam(defaultValue = "false") boolean force) {
        return ResponseEntity.accepted().body(service.start(id, force));
    }

    /** [AI 없이 직접 입력]: AI를 부르지 않고 부호 검토로 넘어간다 */
    @PostMapping("/analysis/manual")
    public ExamDocument startManual(@PathVariable long id) {
        return service.startManual(id);
    }

    /** 분석 진행 상태: RUNNING | DONE | FAILED(error에 이유) | NONE. DONE이면 GET /api/analysis로 결과를 가져온다. */
    @GetMapping("/analysis/status")
    public CodingService.AnalysisStatus analysisStatus(@PathVariable long id) {
        return service.status(id);
    }

    public record CodeRequest(String code, String reviewedWarnings) {}

    public record AcceptRequest(boolean areaConfirmed, String reviewedWarnings) {}

    /** [수정] 후 확정 */
    @PutMapping("/responses/{rid}/code")
    public ExamDocument update(@PathVariable long id, @PathVariable String rid, @RequestBody CodeRequest req) {
        return service.updateCode(id, rid, req.code(), req.reviewedWarnings());
    }

    /** [수락] */
    @PostMapping("/responses/{rid}/accept")
    public ExamDocument accept(@PathVariable long id, @PathVariable String rid,
                               @RequestBody(required = false) AcceptRequest req) {
        return service.accept(id, rid, req != null && req.areaConfirmed(), req == null ? null : req.reviewedWarnings());
    }

    @PostMapping("/responses/{rid}/unconfirm")
    public ExamDocument unconfirm(@PathVariable long id, @PathVariable String rid) {
        return service.unconfirm(id, rid);
    }

    /** [부호 확정] */
    @PostMapping("/coding/confirm")
    public ExamDocument confirmAll(@PathVariable long id) {
        return service.confirmAll(id);
    }

    /** 부호 검토로 되돌리기 */
    @PostMapping("/coding/reopen")
    public ExamDocument reopen(@PathVariable long id) {
        return service.reopen(id);
    }
}
