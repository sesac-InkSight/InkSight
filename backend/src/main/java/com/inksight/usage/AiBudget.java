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

/** 쓸 수 있는 총금액(달러, 이미 쓴 금액 포함). 고칠 때마다 한 줄이 쌓이고 마지막 줄을 쓴다. 남은 금액은 여기서 지금까지 쓴 금액을 모두 뺀 값이다. */
@Entity
@Table(name = "ai_budget")
@Getter
@NoArgsConstructor
public class AiBudget {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "budget_id")
    private Long id;

    @Column(name = "available_usd", nullable = false, precision = 10, scale = 2)
    private BigDecimal availableUsd;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    AiBudget(BigDecimal availableUsd, Long userId) {
        this.availableUsd = availableUsd;
        this.userId = userId;
    }
}
