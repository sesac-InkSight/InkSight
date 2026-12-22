package com.inksight.inquiry;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 문의 사항(테이블 정의서의 INQUIRY). 자바에서는 HTTP 요청과 헷갈리지 않게 Inquiry로 부른다. */
@Entity
@Table(name = "inquiry", indexes = @Index(name = "idx_inquiry_category", columnList = "category"))
@Getter
@Setter
@NoArgsConstructor
public class Inquiry {
    public static final String ANONYMOUS = "익명";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "inquiry_id")
    private Long id;

    /** 본문 */
    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String text;

    /** 버그, 건의, 추가기능, 기타 */
    @Column(nullable = false, length = 45)
    private String category = "기타";

    /** 문의와 관련된 기능(선택) */
    @Column(name = "target_func", length = 100)
    private String targetFunc;

    /** 작성자(users.user_id). 로그인하지 않았으면 비어 있다 */
    @Column(name = "user_id")
    private Long userId;

    /** 작성자 소속 병원. 비우면 화면에 익명으로 보인다 */
    @Column(name = "affiliation", length = 100)
    private String writer;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private InquiryState state = InquiryState.WAITING;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
