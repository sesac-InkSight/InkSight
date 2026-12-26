package com.inksight.exam;

import com.inksight.common.CryptoConverter;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

/**
 * 검사별 보고서 저장 엔티티 (#97).
 * 검사 하나당 최대 하나의 보고서를 저장한다.
 */
@Entity
@Table(name = "exam_report")
@Getter
@Setter
@NoArgsConstructor
public class ExamReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "report_id")
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "exam_id", nullable = false, unique = true)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ExamFile exam;

    /** AI가 최초 생성한 보고서 원본 */
    @Convert(converter = CryptoConverter.class)
    @Column(name = "ai_draft", columnDefinition = "LONGTEXT")
    private String aiDraft;

    /** 임상심리사가 검토하고 수정한 보고서 */
    @Convert(converter = CryptoConverter.class)
    @Column(columnDefinition = "LONGTEXT")
    private String text;

    /** 보고서 해석에 사용한 근거 지표 JSON */
    @Convert(converter = CryptoConverter.class)
    @Column(columnDefinition = "LONGTEXT")
    private String basis;

    @Column(nullable = false)
    private boolean confirmed;

    @Column(name = "ai_model", length = 60)
    private String aiModel;

    @Column(name = "prompt_version", length = 45)
    private String promptVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    private void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    private void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}