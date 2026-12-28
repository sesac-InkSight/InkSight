package com.inksight.account;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.util.WebUtils;

/** 자동 로그인 토큰. 원본은 쿠키에만 두고 DB에는 해시만 저장한다 */
@Component
public class RememberMe {
    private static final String COOKIE = "REMEMBER_ME";

    private final SecureRandom random = new SecureRandom();
    private final RememberTokenRepository tokens;
    private final Duration duration;
    private final String sameSite;
    private final boolean secure;

    public RememberMe(RememberTokenRepository tokens,
                      @Value("${inksight.remember-me-duration:14d}") Duration duration,
                      @Value("${server.servlet.session.cookie.same-site:lax}") String sameSite,
                      @Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        this.tokens = tokens;
        this.duration = duration;
        this.sameSite = sameSite;
        this.secure = secure;
    }

    /** 자동 로그인을 켠다 */
    public void issue(String loginId, HttpServletResponse res) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        LocalDateTime now = LocalDateTime.now();
        tokens.deleteExpired(now);
        tokens.save(new RememberToken(hash(token), loginId, now.plus(duration)));
        writeCookie(res, token, duration);
    }

    public Optional<String> findLoginId(HttpServletRequest req) {
        Cookie c = WebUtils.getCookie(req, COOKIE);
        if (c == null) {
            return Optional.empty();
        }
        return tokens.findByTokenHashAndExpiresAtAfter(hash(c.getValue()), LocalDateTime.now())
            .map(RememberToken::getLoginId);
    }

    /** 이 기기의 자동 로그인만 끈다 */
    public void forget(HttpServletRequest req, HttpServletResponse res) {
        Cookie c = WebUtils.getCookie(req, COOKIE);
        if (c == null) {
            return;
        }
        tokens.deleteByHash(hash(c.getValue()));
        writeCookie(res, "", Duration.ZERO);
    }

    /** 이 계정의 모든 기기에서 끈다 */
    public void forgetAll(String loginId) {
        tokens.deleteByLoginId(loginId);
    }

    public void forgetEveryone() {
        tokens.deleteAllInBatch();
    }

    private void writeCookie(HttpServletResponse res, String value, Duration maxAge) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, value)
            .httpOnly(true).secure(secure).sameSite(sameSite).path("/").maxAge(maxAge).build().toString());
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
