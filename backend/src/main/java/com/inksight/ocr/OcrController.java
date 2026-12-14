package com.inksight.ocr;

import com.inksight.common.AppProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class OcrController {
    private final OcrService service;
    private final AppProperties props;

    public OcrController(OcrService service, AppProperties props) {
        this.service = service;
        this.props = props;
    }

    /** reason: NO_API_KEY(키 없음) / PROVIDER_OFF(키는 있으나 OCR AI 연결이 꺼짐, 더미 모드). available이 true일 때만 null */
    public record Availability(boolean available, String reason) {}

    /** 화면이 "검사지 사진으로 입력"을 열기 전에 실제 AI로 읽을 수 있는 환경인지 확인한다. 키 값은 돌려주지 않는다. */
    @GetMapping("/ocr/status")
    public Availability status() {
        boolean noKey = props.ai() == null || props.ai().apiKey() == null || props.ai().apiKey().isBlank();
        if (noKey) {
            return new Availability(false, "NO_API_KEY");
        }
        if (!"claude".equals(props.ai().ocrProvider())) {
            return new Availability(false, "PROVIDER_OFF");
        }
        return new Availability(true, null);
    }


    /** 사진을 올린다. 저장하고 바로 작업 번호를 돌려주며, 읽기는 뒤에서 한다. */
    @PostMapping("/exams/{examId}/ocr")
    public ResponseEntity<OcrDtos.Job> upload(@PathVariable Long examId, @RequestParam("file") MultipartFile file) {
        OcrJob job = service.create(examId, file);
        service.run(job.getId());
        return ResponseEntity.accepted().body(dto(job));
    }

    @GetMapping("/ocr/{jobId}")
    public OcrDtos.Job get(@PathVariable Long jobId) {
        return dto(service.get(jobId));
    }

    @GetMapping("/ocr/{jobId}/image")
    public ResponseEntity<byte[]> image(@PathVariable Long jobId) {
        OcrJob job = service.get(jobId);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
                .body(service.image(job));
    }

    public record Row(String responseText, String inquiryText) {}

    public record CardRows(@NotNull @Min(1) @Max(10) Integer cardNo, @NotNull List<Row> responses) {}

    public record ConfirmRequest(@NotNull @NotEmpty List<Long> jobIds, @NotNull @NotEmpty List<@Valid CardRows> cards) {}

    public record ConfirmResult(int added) {}

    /** 검사자가 확인·수정한 내용만 검사 기록에 넣는다(초안은 이 호출 전까지 어디에도 저장되지 않는다). 여러 카드를 한 번에 넣는다. */
    @PostMapping("/ocr/confirm")
    public ConfirmResult confirm(@Valid @RequestBody ConfirmRequest req) {
        java.util.Map<Integer, List<String[]>> byCard = new java.util.LinkedHashMap<>();
        for (CardRows c : req.cards()) {
            byCard.computeIfAbsent(c.cardNo(), k -> new java.util.ArrayList<>())
                    .addAll(c.responses().stream().map(r -> new String[] {r.responseText(), r.inquiryText()}).toList());
        }
        return new ConfirmResult(service.confirm(req.jobIds(), byCard));
    }

    private static OcrDtos.Job dto(OcrJob j) {
        return new OcrDtos.Job(j.getId(), j.getExam().getId(), j.getStatus().name(), j.getRawResult(), j.getError(),
                j.getModel(), j.getInputTokens(), j.getOutputTokens());
    }
}
