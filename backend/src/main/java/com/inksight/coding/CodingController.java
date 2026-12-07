package com.inksight.coding;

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
public class CodingController {
    private final CodingService service;

    public CodingController(CodingService service) {
        this.service = service;
    }

    /** [결과지 분석] */
    @PostMapping("/analysis")
    public ExamDocument analyze(@PathVariable long id, @RequestParam(defaultValue = "false") boolean force) {
        return service.analyze(id, force);
    }

    public record CodeRequest(String code) {}

    /** [수정] 후 확정 */
    @PutMapping("/responses/{rid}/code")
    public ExamDocument update(@PathVariable long id, @PathVariable String rid, @RequestBody CodeRequest req) {
        return service.updateCode(id, rid, req.code());
    }

    /** [수락] */
    @PostMapping("/responses/{rid}/accept")
    public ExamDocument accept(@PathVariable long id, @PathVariable String rid) {
        return service.accept(id, rid);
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
