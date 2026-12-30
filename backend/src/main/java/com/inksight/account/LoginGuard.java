package com.inksight.account;

import com.inksight.common.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 계정별 로그인 제한. 새 로그인만 막고 이미 열린 세션은 건드리지 않는다. 서버를 다시 켜면 풀린다. */
@Component
public class LoginGuard {
    private static final DateTimeFormatter UNTIL_FORMAT =
        DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(ZoneId.of("Asia/Seoul"));

    /** 개별로 건 제한 */
    private final Map<String, Instant> guardedUntil = new ConcurrentHashMap<>();
    /** 전체 차단으로 건 제한. 전체 해제 때 개별로 건 것은 남기려고 따로 둔다 */
    private final Map<String, Instant> allGuardedUntil = new ConcurrentHashMap<>();

    /** 로그인을 막고 풀리는 시각을 돌려준다. 이미 막혀 있으면 새 시간으로 바꾼다 */
    public Instant guard(String loginId, Duration duration) {
        Instant until = Instant.now().plus(duration);
        guardedUntil.put(loginId, until);
        return until;
    }

    /** 한 계정의 제한을 푼다. 전체 차단 중이어도 이 계정은 로그인할 수 있게 된다 */
    public void release(String loginId) {
        guardedUntil.remove(loginId);
        allGuardedUntil.remove(loginId);
    }

    public boolean isGuarded(String loginId) {
        return activeUntil(loginId) != null;
    }

    public void requireNotGuarded(String loginId) {
        Instant until = activeUntil(loginId);
        if (until != null) {
            // 초를 버리면 안내한 시각에 아직 막혀 있을 수 있어 1분을 더해 보여 준다
            String text = UNTIL_FORMAT.format(until.plusSeconds(60));
            // 403이면 api.js가 CSRF 문제로 보고 로그인 요청을 한 번 더 보내므로 423을 쓴다
            throw new ApiException(HttpStatus.LOCKED, "로그인이 제한된 계정입니다. " + text + " 이후에 다시 시도해 주세요.");
        }
    }

    /** 여러 계정을 한꺼번에 막는다. 개별로 건 제한은 건드리지 않는다 */
    public Instant guardAll(Collection<String> loginIds, Duration duration) {
        Instant until = Instant.now().plus(duration);
        loginIds.forEach(id -> allGuardedUntil.put(id, until));
        return until;
    }

    /** 전체 차단만 푼다. 개별로 건 제한은 남는다 */
    public void releaseAll() {
        allGuardedUntil.clear();
    }

    /** 제한이 풀리는 시각. 둘 다 걸려 있으면 더 늦은 시각이다. 제한 중이 아니면 null */
    private Instant activeUntil(String loginId) {
        Instant own = activeUntil(guardedUntil, loginId);
        Instant all = activeUntil(allGuardedUntil, loginId);
        if (own == null || all == null) {
            return own == null ? all : own;
        }
        return own.isAfter(all) ? own : all;
    }

    private static Instant activeUntil(Map<String, Instant> guards, String loginId) {
        Instant until = guards.get(loginId);
        if (until == null) {
            return null;
        }
        if (until.isAfter(Instant.now())) {
            return until;
        }
        guards.remove(loginId, until);
        return null;
    }
}
