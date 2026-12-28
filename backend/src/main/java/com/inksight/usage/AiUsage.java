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
import lombok.Setter;

/** AI 요청 한 번의 기록. 검사를 지워도 남는다. 반응 내용과 내담자 정보는 담지 않는다. */
@Entity
@Table(name = "ai_usage")
@Getter
@Setter
@NoArgsConstructor
public class AiUsage {
    public static final String CODING = "CODING";
    public static final String REPORT = "REPORT";
    public static final String JUDGE = "JUDGE";
    public static final String OCR = "OCR";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String PARTIAL = "PARTIAL";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "usage_id")
    private Long id;

    @Column(nullable = false, length = 20)
    private String feature;

    @Column(name = "exam_id")
    private Long examId;

    @Column(name = "user_id")
    private Long userId;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "total_count", nullable = false)
    private int totalCount;

    @Column(name = "failed_count", nullable = false)
    private int failedCount;

    @Column(name = "error_code", length = 30)
    private String errorCode;

    @Column(name = "ai_model", length = 60)
    private String aiModel;

    @Column(name = "prompt_version", length = 45)
    private String promptVersion;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "cached_tokens", nullable = false)
    private long cachedTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    @Column(name = "cost_usd", precision = 12, scale = 6)
    private BigDecimal costUsd;

    @Column(name = "elapsed_ms", nullable = false)
    private long elapsedMs;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
