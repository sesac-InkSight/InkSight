package com.inksight.ocr;

import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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

    private final AdminUserRepository users;

    public OcrController(OcrService service, AppProperties props, OcrQuota quota, AdminUserRepository users) {
        this.users = users;
        this.service = service;
        this.props = props;
        this.quota = quota;
    }

    private static boolean loggedIn(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    /** 관리자는 횟수 제한이 없다 */
    private static boolean admin(Authentication auth) {
        return loggedIn(auth) && auth.getAuthorities().stream().anyMatch(a -> ("ROLE_" + AdminUser.ROLE_ADMIN).equals(a.getAuthority()));
    }

    private static final String CONSENT_REQUIRED = "OCR_CONSENT_REQUIRED";

    private boolean consented(Authentication auth) {
        return users.findByEmail(auth.getName()).map(u -> u.getOcrConsentAt() != null).orElse(false);
    }

    /**
     * reason: LOGIN_REQUIRED(로그인하지 않음) | PROVIDER_OFF(OCR이 AI 서버에 연결되어 있지 않음, 더미 모드) | OCR_LIMIT_REACHED(횟수를 모두 씀).
     * available이 true일 때만 null. limit: 계정당 사진 읽기 한도(0이면 제한 없음, 관리자는 늘 0), used: 이 계정이 쓴 횟수,
     * consented: 사진 읽기 개인정보 수집에 이미 동의했는지
     */
    public record Availability(boolean available, String reason, int limit, int used, boolean consented) {}

    /** 화면이 "검사지 사진으로 입력"을 열기 전에 실제 AI로 읽을 수 있는 환경인지 확인한다. */
    @GetMapping("/ocr/status")
    public Availability status(Authentication auth) {
        if (!loggedIn(auth)) {
            return new Availability(false, "LOGIN_REQUIRED", 0, 0, false);
        }
        int limit = admin(auth) ? 0 : quota.limit();
        int used = quota.used("account:" + auth.getName());
        boolean consented = consented(auth);
        if (quota.exhausted()) {
            return new Availability(false, OcrQuota.PROVIDER_EXHAUSTED, limit, used, consented);
        }
        if (props.ai() == null || !"server".equals(props.ai().ocrProvider())) {
            return new Availability(false, "PROVIDER_OFF", limit, used, consented);
        }
        if (limit > 0 && used >= limit) {
            return new Availability(false, OcrQuota.LIMIT_REACHED, limit, used, consented);
        }
        return new Availability(true, null, limit, used, consented);
    }


    /** 개인정보 수집 동의를 계정에 남긴다. 처음 동의한 때를 그대로 둔다 */
    @PostMapping("/ocr/consent")
    public ResponseEntity<Void> consent(Authentication auth) {
        AdminUser u = users.findByEmail(auth.getName())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
        if (u.getOcrConsentAt() == null) {
            u.setOcrConsentAt(LocalDateTime.now());
            users.save(u);
        }
        return ResponseEntity.noContent().build();
    }

    /** 사진을 올린다. 저장하고 바로 작업 번호를 돌려주며, 읽기는 뒤에서 한다. */
    @PostMapping("/ocr")
    public ResponseEntity<OcrDtos.Job> upload(@RequestParam Long examId, @RequestParam("file") MultipartFile file,
                                              @RequestParam(required = false) String batch, Authentication auth) {
        return accept(examId, file, batch, auth, false);
    }

    /** 불러오기: 문서를 올린다. 작업·횟수·대기열은 사진 읽기와 같이 쓴다. */
    @PostMapping("/ocr/import")
    public ResponseEntity<OcrDtos.Job> importDocument(@RequestParam Long examId, @RequestParam("file") MultipartFile file,
                                                      @RequestParam(required = false) String batch, Authentication auth) {
        return accept(examId, file, batch, auth, true);
    }

    private ResponseEntity<OcrDtos.Job> accept(Long examId, MultipartFile file, String batch, Authentication auth, boolean document) {
        if (!consented(auth)) { // 동의 창을 거치지 않고 API를 직접 불러도 파일을 받지 않는다
            throw new ApiException(HttpStatus.FORBIDDEN, CONSENT_REQUIRED, "사진 읽기와 불러오기를 쓰려면 먼저 개인정보 수집에 동의해 주세요.");
        }
        if (quota.exhausted()) { // 횟수를 쓰기 전에 거절한다. AI는 이미 바닥이라 불러도 실패한다
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, OcrQuota.PROVIDER_EXHAUSTED, OcrQuota.EXHAUSTED_MESSAGE);
        }
        String key = "account:" + auth.getName(); // 로그인하지 않으면 SecurityConfig가 여기까지 오기 전에 거절한다
        Runnable refund = admin(auth) ? null : quota.use(key, batch);
        OcrJob job;
        try {
            job = service.create(examId, file, document);
        } catch (RuntimeException e) {
            if (refund != null) {
                refund.run(); // 사진을 받지 못했으면 AI를 부르지 않았으므로 횟수를 쓰지 않은 것으로 한다
            }
            throw e;
        }
        service.run(job.getId(), refund);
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
