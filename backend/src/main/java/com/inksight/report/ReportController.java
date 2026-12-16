package com.inksight.report;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamState;
import com.inksight.score.ScoreService;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/exams/{id}")
public class ReportController {
    private final ReportService reports;
    private final ScoreService scores;
    private final DocxExporter docx;

    public ReportController(ReportService reports, ScoreService scores, DocxExporter docx) {
        this.reports = reports;
        this.scores = scores;
        this.docx = docx;
    }

    /** 구조적 요약 값 고치기 */
    @PutMapping("/summary")
    public ExamDocument saveSummary(@PathVariable long id, @RequestBody Map<String, Object> overrides) {
        return scores.saveOverrides(id, overrides);
    }

    /** [점수 확정] → 보고서 초안 */
    @PostMapping("/summary/confirm")
    public ExamDocument confirmSummary(@PathVariable long id) {
        return reports.confirmSummary(id);
    }

    @PostMapping("/summary/reopen")
    public ExamDocument backToSummary(@PathVariable long id) {
        return reports.backToSummary(id);
    }

    public record TextRequest(String text) {}

    @PutMapping("/report")
    public ExamDocument saveReport(@PathVariable long id, @RequestBody TextRequest req) {
        return reports.saveText(id, req.text());
    }

    /** [보고서 확정] → 작성 완료 */
    @PostMapping("/report/confirm")
    public ExamDocument confirmReport(@PathVariable long id) {
        return reports.confirm(id);
    }

    @PostMapping("/report/reopen")
    public ExamDocument reopenReport(@PathVariable long id) {
        return reports.reopen(id);
    }

    @GetMapping("/report.docx")
    public ResponseEntity<byte[]> download(@PathVariable long id,
                                           @RequestHeader(value = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        ExamDocument doc = reports.forDownload(id);
        String suffix = doc.getState() == ExamState.COMPLETE ? "" : "_" + doc.getState().getLabel().replace(" ", "");
        String date = doc.getCreatedAt() == null ? "" : "_" + doc.getCreatedAt().split("T", 2)[0];
        String code = doc.getClientCode() == null ? String.valueOf(id) : doc.getClientCode();
        String name = doc.getDownloadName();
        if (name == null || name.isBlank()) {
            name = "결과지_" + code + date + suffix;
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".docx")) {
            name += ".docx";
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(docx.export(doc, DocxExporter.fontFor(userAgent))); // Mac은 Apple SD Gothic Neo, 그 밖에는 맑은 고딕
    }
}
