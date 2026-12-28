package com.inksight.usage;

import com.inksight.exam.ExamDtos.PageResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 [AI 사용량] 화면 API. /api/admin/** 는 관리자만 부를 수 있다(SecurityConfig). */
@RestController
@RequestMapping("/api/admin/usage")
public class AdminUsageController {
    private static final String AMOUNT = "금액은 0 이상, 소수점 아래 두 자리까지 입력해 주세요.";

    /** budgetUsd: 전체 예산(달러), spentBeforeUsd: 사용량을 기록하기 전에 이미 쓴 금액(달러) */
    public record BudgetRequest(
            @NotNull(message = AMOUNT) @DecimalMin(value = "0", message = AMOUNT)
            @Digits(integer = 8, fraction = 2, message = AMOUNT) BigDecimal budgetUsd,
            @NotNull(message = AMOUNT) @DecimalMin(value = "0", message = AMOUNT)
            @Digits(integer = 8, fraction = 2, message = AMOUNT) BigDecimal spentBeforeUsd) {}

    private final AiUsageService service;

    public AdminUsageController(AiUsageService service) {
        this.service = service;
    }

    @GetMapping
    public AiUsageService.Summary summary() {
        return service.summary();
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
        return service.changeBudget(body.budgetUsd(), body.spentBeforeUsd());
    }
}
