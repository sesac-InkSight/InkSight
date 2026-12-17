package com.inksight.ocr;

import com.inksight.common.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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
    private final OcrQuota quota;

    public OcrController(OcrService service, AppProperties props, OcrQuota quota) {
        this.service = service;
        this.props = props;
        this.quota = quota;
    }

    /** 횟수를 세는 단위: 로그인한 계정, 로그인하지 않았으면 접속 IP */
    private static String quotaKey(Authentication auth, HttpServletRequest req) {
        boolean known = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        return known ? "account:" + auth.getName() : "ip:" + req.getRemoteAddr();
    }

    /**
     * reason: PROVIDER_OFF(OCR이 AI 서버에 연결되어 있지 않음, 더미 모드) | OCR_LIMIT_REACHED(횟수를 모두 씀). available이 true일 때만 null.
     * limit: 계정당 사진 읽기 한도(0이면 제한 없음), used: 이 계정이 쓴 횟수
     */
    public record Availability(boolean available, String reason, int limit, int used) {}

    /** 화면이 "검사지 사진으로 입력"을 열기 전에 실제 AI로 읽을 수 있는 환경인지 확인한다. */
    @GetMapping("/ocr/status")
    public Availability status(Authentication auth, HttpServletRequest req) {
        int used = quota.used(quotaKey(auth, req));
        if (props.ai() == null || !"server".equals(props.ai().ocrProvider())) {
            return new Availability(false, "PROVIDER_OFF", quota.limit(), used);
        }
        if (quota.limit() > 0 && used >= quota.limit()) {
            return new Availability(false, OcrQuota.LIMIT_REACHED, quota.limit(), used);
        }
        return new Availability(true, null, quota.limit(), used);
    }


    /** 사진을 올린다. 저장하고 바로 작업 번호를 돌려주며, 읽기는 뒤에서 한다. */
    @PostMapping("/ocr")
    public ResponseEntity<OcrDtos.Job> upload(@RequestParam Long examId, @RequestParam("file") MultipartFile file,
                                              Authentication auth, HttpServletRequest req) {
        String key = quotaKey(auth, req);
        quota.use(key);
        OcrJob job;
        try {
            job = service.create(examId, file);
        } catch (RuntimeException e) {
            quota.refund(key); // 사진을 받지 못했으면 AI를 부르지 않았으므로 횟수를 쓰지 않은 것으로 한다
            throw e;
        }
        service.run(job.getId());
        return ResponseEntity.accepted().body(dto(job));
    }

    /** 화면에 들어올 때 부른다. 그 검사에서 기록에 추가하지 않은 작업과 사진을 모두 지운다. */
    @DeleteMapping("/ocr")
    public java.util.Map<String, Integer> discardOpen(@RequestParam Long examId) {
        return java.util.Map.of("discarded", service.discardOpen(examId));
    }

    /** 화면에서 사진을 지울 때 부른다. 작업과 사진 파일을 지우고, 10장 제한에서도 빠진다. */
    @DeleteMapping("/ocr/{jobId}")
    public ResponseEntity<Void> discard(@PathVariable Long jobId) {
        service.discard(jobId);
        return ResponseEntity.noContent().build();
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
