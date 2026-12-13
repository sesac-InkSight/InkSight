package com.inksight.ocr;

import com.inksight.common.CryptoConverter;
import com.inksight.exam.ExamFile;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** 검사지 사진 한 장을 읽는 작업. 결과(rawResult)는 AI 원본 JSON 초안이다. */
@Entity
@Table(name = "ocr_job")
@Getter
@Setter
@NoArgsConstructor
public class OcrJob {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ocr_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "exam_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ExamFile exam;

    @Column(name = "image_path", nullable = false, length = 300)
    private String imagePath;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OcrStatus status = OcrStatus.PENDING;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "raw_result", columnDefinition = "TEXT")
    private String rawResult;

    @Column(length = 500)
    private String error;

    @Column(length = 60)
    private String model;

    @Column(name = "input_tokens")
    private Long inputTokens;

    @Column(name = "output_tokens")
    private Long outputTokens;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;
}
