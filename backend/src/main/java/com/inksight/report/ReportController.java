package com.inksight.report;

import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamState;
import com.inksight.score.ScoreService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/exams/{id}")
public class ReportController {
    private final ReportService reports;
    private final ScoreService scores;
    private final DocxExporter docx;
    private final HwpxExporter hwpx;

    public ReportController(ReportService reports, ScoreService scores, DocxExporter docx, HwpxExporter hwpx) {
        this.reports = reports;
        this.scores = scores;
        this.docx = docx;
        this.hwpx = hwpx;
    }

    /** [점수 확정] → 보고서 초안. ai=false면 [보고서 직접 작성]으로 빈 보고서를 연다 */
    @PostMapping("/summary/confirm")
    public ExamDocument confirmSummary(@PathVariable long id, @RequestParam(required = false) Long recordVersion,
                                       @RequestParam(defaultValue = "true") boolean ai) {
        return reports.confirmSummary(id, recordVersion, ai);
    }

    @PostMapping("/summary/reopen")
    public ExamDocument backToSummary(@PathVariable long id) {
        return reports.backToSummary(id);
    }

    public record TextRequest(String text, String baseText) {}

    @PutMapping("/report")
    public ExamDocument saveReport(@PathVariable long id, @RequestBody TextRequest req) {
        return reports.saveText(id, req.text(), req.baseText());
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
        String name = "결과지_" + doc.getClientCode() + "_" + doc.getExamDate() + suffix + ".docx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .body(docx.export(doc, DocxExporter.fontFor(userAgent))); // Mac은 Apple SD Gothic Neo, 그 밖에는 맑은 고딕
    }

    @GetMapping("/report.hwpx")
    public ResponseEntity<byte[]> downloadHwpx(@PathVariable long id) {
        ExamDocument doc = reports.forDownload(id);
        String suffix = doc.getState() == ExamState.COMPLETE ? "" : "_" + doc.getState().getLabel().replace(" ", "");
        String name = "결과지_" + doc.getClientCode() + "_" + doc.getExamDate() + suffix + ".hwpx";
        byte[] body = hwpx.export(doc);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType("application/vnd.hancom.hwpx"))
                .body(body);
    }
}
