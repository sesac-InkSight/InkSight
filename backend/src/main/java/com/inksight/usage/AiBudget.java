package com.inksight.usage;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 전체 AI 예산(달러). 고칠 때마다 한 줄이 쌓이고 마지막 줄을 쓴다. */
@Entity
@Table(name = "ai_budget")
@Getter
@NoArgsConstructor
public class AiBudget {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "budget_id")
    private Long id;

    @Column(name = "budget_usd", nullable = false, precision = 10, scale = 2)
    private BigDecimal budgetUsd;

    /** 사용량을 기록하기 전에 이미 쓴 금액 */
    @Column(name = "spent_before_usd", nullable = false, precision = 10, scale = 2)
    private BigDecimal spentBeforeUsd;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    AiBudget(BigDecimal budgetUsd, BigDecimal spentBeforeUsd, Long userId) {
        this.budgetUsd = budgetUsd;
        this.spentBeforeUsd = spentBeforeUsd;
        this.userId = userId;
    }
}
