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
 * 계정(테이블 정의서의 USER). 관리자(ADMIN)와 임상심리사(USER)가 함께 들어 있다. user는 H2에서 예약어라 application.yml에서 허용해 둔다.
 * 로그인할 때 쓰는 값은 email 칸에 둔다. 임상심리사는 이메일, 관리자는 이메일이 아닌 아이디다.
 */
@Entity
@Table(name = "user")
@Getter
@Setter
@NoArgsConstructor
public class AdminUser {
    public static final String ROLE_ADMIN = "ADMIN";
    /** 임상심리사. 테이블 정의서의 role 값(USER/ADMIN)을 따른다. */
    public static final String ROLE_USER = "USER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long id;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    /** bcrypt 해시. 원문은 저장하지 않는다. */
    @Column(nullable = false, length = 255)
    private String password;

    /** ADMIN 또는 USER(임상심리사) */
    @Column(nullable = false, length = 20)
    private String role = ROLE_USER;

    /** 소속 병원(테이블 정의서의 work). 선택 */
    @Column(length = 100)
    private String work;

    /** 관리자가 발급한 임시 비밀번호로 바뀐 상태. 로그인하면 비밀번호 변경 화면으로 보낸다. */
    @Column(name = "temp_password")
    private Boolean tempPassword;

    public boolean isUsingTempPassword() {
        return Boolean.TRUE.equals(tempPassword);
    }

    @Column(name = "enroll_at", nullable = false)
    private LocalDateTime enrollAt;

    @PrePersist
    void onCreate() {
        enrollAt = LocalDateTime.now();
    }
}
