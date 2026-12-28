package com.inksight.account;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

public interface RememberTokenRepository extends JpaRepository<RememberToken, String> {
    Optional<RememberToken> findByTokenHashAndExpiresAtAfter(String tokenHash, LocalDateTime now);

    @Transactional
    @Modifying
    @Query("delete from RememberToken t where t.tokenHash = :hash")
    void deleteByHash(@Param("hash") String hash);

    @Transactional
    @Modifying
    @Query("delete from RememberToken t where t.loginId = :loginId")
    void deleteByLoginId(@Param("loginId") String loginId);

    @Transactional
    @Modifying
    @Query("delete from RememberToken t where t.expiresAt < :now")
    void deleteExpired(@Param("now") LocalDateTime now);
}
