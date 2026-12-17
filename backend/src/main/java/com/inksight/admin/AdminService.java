package com.inksight.admin;

import com.inksight.common.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 관리자 계정: 첫 관리자 가입, 로그인 확인, 관리자 추가 */
@Service
public class AdminService {
    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK = Duration.ofMinutes(5);
    /** 마지막 실패로부터 이만큼 지나면 실패 횟수를 처음부터 센다(기록도 지운다) */
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(10);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AdminUserRepository users;
    private final PasswordEncoder encoder;
    /** 아이디별 로그인 실패 기록. 5번 틀리면 5분 동안 막는다(서버를 다시 켜면 초기화). 지난 기록은 지우고 개수에 상한을 둔다. */
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();
    /** 기록해 둘 아이디 수의 상한. 없는 아이디를 계속 보내도 메모리가 무한히 늘지 않게 한다 */
    int maxTracked = 10_000;
    /** 아이디가 없을 때도 비밀번호 비교 시간을 비슷하게 맞추려는 값 */
    private final String dummyHash;

    public AdminService(AdminUserRepository users, PasswordEncoder encoder) {
        this.users = users;
        this.encoder = encoder;
        this.dummyHash = encoder.encode("timing-equalizer");
    }

    /** 관리자가 한 명도 없을 때만 가입 화면을 연다 */
    public boolean signupOpen() {
        return users.countByRole(AdminUser.ROLE_ADMIN) == 0;
    }

    /** 첫 관리자 가입. 이미 관리자가 있으면 막는다(동시에 두 명이 가입하지 못하게 synchronized). */
    @Transactional
    public synchronized AdminUser signupFirst(String loginId, String password) {
        if (!signupOpen()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "이미 관리자가 있습니다. 기존 관리자에게 계정 추가를 요청해 주세요.");
        }
        return create(loginId, password);
    }

    /** 로그인한 관리자가 새 관리자를 추가한다 */
    @Transactional
    public synchronized AdminUser add(String loginId, String password) {
        return create(loginId, password);
    }

    private AdminUser create(String loginId, String password) {
        if (users.existsByLoginId(loginId)) {
            throw ApiException.conflict("이미 쓰고 있는 아이디입니다.");
        }
        AdminUser u = new AdminUser();
        u.setRole(AdminUser.ROLE_ADMIN);
        u.setLoginId(loginId);
        u.setPassword(encoder.encode(password));
        return users.save(u);
    }

    /** 관리자 로그인 */
    public AdminUser authenticate(String loginId, String password) {
        return authenticate(loginId, password, AdminUser.ROLE_ADMIN);
    }

    /**
     * 아이디와 비밀번호가 맞고 역할이 같으면 계정을 돌려준다. 틀리면 이유를 구분하지 않고 같은 문구로 알린다.
     * 같은 아이디로 5번 틀리면 5분 동안 막는다.
     */
    public AdminUser authenticate(String loginId, String password, String role) {
        String key = role + ":" + loginId;
        Failures f = failures.get(key);
        if (f != null && f.lockedUntil != null && Instant.now().isBefore(f.lockedUntil)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "로그인을 여러 번 실패했습니다. 5분 뒤에 다시 시도해 주세요.");
        }
        AdminUser u = users.findByLoginId(loginId).filter(x -> role.equals(x.getRole())).orElse(null);
        boolean ok = encoder.matches(password, u == null ? dummyHash : u.getPassword());
        if (u == null || !ok) {
            prune();
            failures.compute(key, (k, old) -> {
                Failures n = old == null || old.lockedUntil != null || old.expired(Instant.now()) ? new Failures() : old;
                n.count++;
                n.lastAt = Instant.now();
                if (n.count >= MAX_FAILURES) {
                    n.lockedUntil = Instant.now().plus(LOCK);
                }
                return n;
            });
            throw new ApiException(HttpStatus.UNAUTHORIZED,
                    AdminUser.ROLE_USER.equals(role) ? "이메일 또는 비밀번호가 맞지 않습니다." : "아이디 또는 비밀번호가 맞지 않습니다.");
        }
        failures.remove(key);
        return u;
    }

    public List<AdminDtos.AdminItem> list() {
        return users.findAllByRoleOrderByIdAsc(AdminUser.ROLE_ADMIN).stream()
                .map(u -> new AdminDtos.AdminItem(u.getId(), u.getLoginId(), u.getRole(), FMT.format(u.getEnrollAt())))
                .toList();
    }

    /** 상한을 넘으면 지난 기록부터 지우고, 그래도 넘으면 오래된 것부터 지운다. */
    private void prune() {
        if (failures.size() < maxTracked) {
            return;
        }
        Instant now = Instant.now();
        failures.values().removeIf(f -> f.expired(now));
        if (failures.size() >= maxTracked) {
            failures.entrySet().stream()
                    .sorted(java.util.Comparator.comparing(e -> e.getValue().lastAt))
                    .limit(failures.size() - maxTracked + 1L)
                    .map(Map.Entry::getKey).toList().forEach(failures::remove);
        }
    }

    int trackedFailures() {
        return failures.size();
    }

    private static final class Failures {
        int count;
        Instant lockedUntil;
        Instant lastAt = Instant.now();

        /** 잠금이 끝났거나 마지막 실패가 오래됐으면 더 기억할 필요가 없다 */
        boolean expired(Instant now) {
            return lockedUntil != null ? now.isAfter(lockedUntil) : now.isAfter(lastAt.plus(FAILURE_WINDOW));
        }
    }
}
