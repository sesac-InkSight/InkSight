package com.inksight.usage;

import com.inksight.exam.ExamDtos.PageResult;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 관리자 [AI 사용량] 화면 API. /api/admin/** 는 관리자만 부를 수 있다(SecurityConfig). */
@RestController
@RequestMapping("/api/admin/usage")
public class AdminUsageController {
    private static final String AMOUNT = "금액은 0 이상, 소수점 아래 두 자리까지 입력해 주세요.";

    /** availableUsd: 쓸 수 있는 총금액(달러, 이미 쓴 금액 포함) */
    public record BudgetRequest(
            @NotNull(message = AMOUNT) @DecimalMin(value = "0", message = AMOUNT)
            @Digits(integer = 8, fraction = 2, message = AMOUNT) BigDecimal availableUsd) {}

    private final AiUsageService service;
    private final UsageStream stream;

    public AdminUsageController(AiUsageService service, UsageStream stream) {
        this.service = service;
        this.stream = stream;
    }

    @GetMapping
    public AiUsageService.Summary summary() {
        return service.summary();
    }

    /** 사용량이 바뀔 때마다 신호를 보낸다. 화면은 신호를 받으면 위의 값을 다시 조회한다 */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletResponse res) {
        res.setHeader("X-Accel-Buffering", "no"); // nginx가 신호를 모아 두지 않고 바로 넘기게 한다
        return stream.connect();
    }

    /** 요청 하나하나. status: SUCCEEDED | PARTIAL | FAILED, 비우면 전체 */
    @GetMapping("/requests")
    public PageResult<AiUsageService.Item> requests(@RequestParam(required = false) String status,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "20") int size) {
        return service.requests(status, page, size);
    }

    @PutMapping("/budget")
    public AiUsageService.Summary changeBudget(@Valid @RequestBody BudgetRequest body) {
        return service.changeBudget(body.availableUsd());
    }
}
