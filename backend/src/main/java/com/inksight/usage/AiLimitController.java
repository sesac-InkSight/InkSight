package com.inksight.usage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 로그인한 사람이 오늘 쓸 수 있는 AI 횟수. 분석 화면의 버튼 옆에 보여 준다. */
@RestController
public class AiLimitController {
    private final AiUsageService usage;

    public AiLimitController(AiUsageService usage) {
        this.usage = usage;
    }

    @GetMapping("/api/ai-limit")
    public AiUsageService.DailyLimit get() {
        return usage.dailyLimit();
    }
}
