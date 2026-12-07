package com.inksight.admin;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 관리자 계정(테이블 정의서의 USER). USER는 DB 예약어라 테이블 이름은 users로 둔다.
 * 정의서의 로그인 아이디 컬럼 id는 PK와 헷갈리지 않게 login_id로 둔다.
 */
@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class AdminUser {
    public static final String ROLE_ADMIN = "ADMIN";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long id;

    @Column(name = "login_id", nullable = false, unique = true, length = 45)
    private String loginId;

    /** bcrypt 해시. 원문은 저장하지 않는다. */
    @Column(nullable = false, length = 255)
    private String password;

    /** 지금은 ADMIN만 있다 */
    @Column(nullable = false, length = 45)
    private String role = ROLE_ADMIN;

    @Column(name = "enroll_at", nullable = false)
    private LocalDateTime enrollAt;

    @PrePersist
    void onCreate() {
        enrollAt = LocalDateTime.now();
    }
}
