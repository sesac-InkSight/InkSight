package com.inksight.notice;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 공지 사항(테이블 정의서의 NOTICE). 중요도 1이 가장 중요하고(1 긴급, 2 중요, 3 일반, 4 참고), 기본은 2. */
@Entity
@Table(name = "notice")
@Getter
@Setter
@NoArgsConstructor
public class Notice {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notice_id")
    private Long id;

    @Column(nullable = false, length = 200)
    private String title;

    /** 본문. 4000자 제한은 서비스에서 검사한다 */
    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String text;

    /** 작성자(users.user_id) */
    @Column(name = "user_id")
    private Long userId;

    @Column(nullable = false)
    private int priority = 2;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
