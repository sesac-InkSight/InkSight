package com.inksight.exam;

import com.inksight.common.CryptoConverter;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AI 보고서 품질 평가 이력 (#97).
 * 평가할 때마다 새 행을 저장하며 기존 평가를 덮어쓰지 않는다.
 */
@Entity
@Table(name = "exam_report_judge")
@Getter
@Setter
@NoArgsConstructor
public class ExamReportJudge {

    public enum Status {
        SUCCEEDED,
        FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "judge_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "report_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ExamReport report;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "evaluated_content", columnDefinition = "LONGTEXT", nullable = false)
    private String evaluatedContent;

    @Column(name = "content_hash", columnDefinition = "CHAR(64)", nullable = false)
    private String contentHash;

    @Column(name = "report_prompt_version", length = 45)
    private String reportPromptVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false, columnDefinition = "VARCHAR(20)")
    private Status status;

    @Column(name = "clinical_score", precision = 5, scale = 2)
    private BigDecimal clinicalScore;

    @Column(name = "writing_score", precision = 5, scale = 2)
    private BigDecimal writingScore;

    @Column(name = "additional_review_required")
    private Boolean additionalReviewRequired;

    @Column(name = "critical_issue_count")
    private Integer criticalIssueCount;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "result", columnDefinition = "LONGTEXT")
    private String result;

    @Column(name = "error_code", length = 50)
    private String errorCode;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "error_message", columnDefinition = "LONGTEXT")
    private String errorMessage;

    @Column(name = "judge_model", length = 60)
    private String judgeModel;

    @Column(name = "judge_prompt_version", length = 45)
    private String judgePromptVersion;

    @Column(name = "judge_prompt_fingerprint", length = 12)
    private String judgePromptFingerprint;

    @Column(name = "input_tokens")
    private Long inputTokens;

    @Column(name = "output_tokens")
    private Long outputTokens;

    @Column(name = "estimated_cost_usd", precision = 10, scale = 6)
    private BigDecimal estimatedCostUsd;

    @Column(name = "elapsed_seconds", precision = 10, scale = 3)
    private BigDecimal elapsedSeconds;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    private void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
