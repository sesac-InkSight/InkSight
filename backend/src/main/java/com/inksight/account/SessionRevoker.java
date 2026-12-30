package com.inksight.account;

import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 비밀번호를 재설정하면 그 전에 로그인해 열려 있던 세션을 끊는다.
 * 계정별로 "이 시각 이전에 로그인한 세션은 무효"라는 시각만 기억하고, 요청마다 {@link RevokedSessionFilter}가 확인한다.
 * 세션이 서버 메모리에만 있으므로 이 기록도 메모리에 둔다.
 * shortcut: 서버를 다시 켜면 세션도 함께 사라지니 기록이 없어져도 된다. 서버를 여러 대로 늘리면 공유 저장소로 옮긴다.
 */
@Component
public class SessionRevoker {
    static final String LOGIN_AT = "inksight.loginAt";

    private final Map<String, Instant> revokedBefore = new ConcurrentHashMap<>();

    private final RememberMe rememberMe;

    private volatile Instant allRevokedBefore = Instant.MIN;

    public SessionRevoker(RememberMe rememberMe) {
        this.rememberMe = rememberMe;
    }

    /** 로그인할 때 세션에 시각을 적어 둔다. */
    public void markLogin(HttpSession session) {
        session.setAttribute(LOGIN_AT, Instant.now());
    }

    /** 이 계정의 지금까지 로그인한 세션을 모두 무효로 한다. */
    public void revokeAll(String loginId) {
        revokedBefore.put(loginId, Instant.now());
        rememberMe.forgetAll(loginId);
    }

    public void revokeAllUser() {
        allRevokedBefore = Instant.now();
        rememberMe.forgetEveryone();
    }

    public boolean isRevoked(String loginId, HttpSession session) {
        Instant all = allRevokedBefore;
        Instant own = revokedBefore.getOrDefault(loginId, Instant.MIN);
        Instant cutoff = own.isAfter(all) ? own : all;
        if (cutoff.equals(Instant.MIN)) {
            return false;
        }
        return !(session.getAttribute(LOGIN_AT) instanceof Instant at) || at.isBefore(cutoff);
    }
}
