package com.inksight.inquiry;

import com.inksight.exam.ExamDtos.PageResult;
import com.inksight.inquiry.InquiryService.InquiryItem;
import com.inksight.inquiry.InquiryService.InquiryRequest;
import com.inksight.inquiry.InquiryService.Options;
import com.inksight.inquiry.InquiryService.StateRequest;
import com.inksight.common.ApiException;
import com.inksight.common.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 문의 작성은 누구나(/api/inquiries), 조회와 상태 변경은 관리자만(/api/admin/inquiries) */
@RestController
public class InquiryController {
    private final InquiryService inquiries;
    // 로그인 없이도 쓸 수 있어 스팸이 쌓이지 않게 시간당 횟수를 제한한다. 한 병원이 같은 IP를 쓰므로 IP 한도는 계정보다 넉넉하다
    private final RateLimiter perAccount = new RateLimiter(10, Duration.ofHours(1));
    private final RateLimiter perIp = new RateLimiter(30, Duration.ofHours(1));

    public InquiryController(InquiryService inquiries) {
        this.inquiries = inquiries;
    }

    @GetMapping("/api/inquiries/options")
    public Options options() {
        return inquiries.options();
    }

    /** 작성 결과로는 접수 번호만 돌려준다(다른 사람의 문의는 볼 수 없다) */
    @PostMapping("/api/inquiries")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Long> create(@Valid @RequestBody InquiryRequest body, HttpServletRequest req, Authentication auth) {
        boolean loggedIn = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        if (!perIp.allow(req.getRemoteAddr()) || (loggedIn && !perAccount.allow(auth.getName()))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "문의를 너무 많이 보냈습니다. 잠시 후 다시 보내 주세요.");
        }
        return Map.of("id", inquiries.create(body).id());
    }

    @GetMapping("/api/admin/inquiries")
    public PageResult<InquiryItem> list(@RequestParam(required = false) InquiryState state,
                                        @RequestParam(required = false) String category,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "10") int size) {
        return inquiries.list(state, category, page, size);
    }

    @GetMapping("/api/admin/inquiries/counts")
    public Map<String, Long> counts() {
        return inquiries.counts();
    }

    @PatchMapping("/api/admin/inquiries")
    public InquiryItem changeState(@Valid @RequestBody StateRequest body) {
        return inquiries.changeState(body.id(), body.state());
    }
}
