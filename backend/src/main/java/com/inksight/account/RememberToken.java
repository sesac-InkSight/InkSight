package com.inksight.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** 자동 로그인 토큰. 원본이 아니라 해시만 저장한다 */
@Entity
@Table(name = "remember_token")
public class RememberToken {
    @Id
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "login_id", nullable = false)
    private String loginId;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    protected RememberToken() {}

    public RememberToken(String tokenHash, String loginId, LocalDateTime expiresAt) {
        this.tokenHash = tokenHash;
        this.loginId = loginId;
        this.expiresAt = expiresAt;
    }

    public String getLoginId() {
        return loginId;
    }
}
