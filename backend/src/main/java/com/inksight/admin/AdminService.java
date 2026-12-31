package com.inksight.admin;

import com.inksight.account.LoginGuard;
import com.inksight.account.SessionRevoker;
import com.inksight.common.ApiException;
import com.inksight.common.RateLimiter;
import com.inksight.exam.ExamFileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 관리자 계정: 첫 관리자 가입, 로그인 확인, 관리자 추가 */
@Service
public class AdminService {
    private static final Logger log = LoggerFactory.getLogger(AdminService.class);
    /** 같은 아이디를 같은 IP에서 이만큼 틀리면 그 조합을 잠근다. 남이 다른 IP에서 틀려도 본인은 잠기지 않는다 */
    private static final int MAX_PER_ACCOUNT_AND_IP = 5;
    /** 한 IP가 여러 아이디를 돌려 가며 시도하는 것을 막는다 */
    private static final int MAX_PER_IP = 20;
    /** 여러 IP로 흩어진 대입 공격을 막는 마지막 안전장치. 남이 일부러 잠그려면 이만큼 틀려야 하므로 값을 크게 둔다 */
    private static final int MAX_PER_ACCOUNT = 50;
    private static final Duration LOCK = Duration.ofMinutes(5);
    /** 마지막 실패로부터 이만큼 지나면 실패 횟수를 처음부터 센다(기록도 지운다) */
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(10);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 열려 있는 세션으로 지금 비밀번호를 계속 맞춰 보지 못하게 한다 */
    private final RateLimiter passwordChecks = new RateLimiter(5, Duration.ofMinutes(5));
    /** 첫 관리자 가입 키를 계속 맞춰 보지 못하게 한다(IP마다) */
    private final RateLimiter signupKeyChecks = new RateLimiter(5, Duration.ofMinutes(5));
    private final AdminUserRepository users;
    private final PasswordEncoder encoder;
    /** 로그인 실패 기록(서버를 다시 켜면 초기화). 지난 기록은 지우고 개수에 상한을 둔다. */
    private final Tracker pairs = new Tracker(MAX_PER_ACCOUNT_AND_IP);
    private final Tracker ips = new Tracker(MAX_PER_IP);
    private final Tracker accounts = new Tracker(MAX_PER_ACCOUNT);
    /** 기록해 둘 항목 수의 상한. 없는 아이디를 계속 보내도 메모리가 무한히 늘지 않게 한다 */
    int maxTracked = 10_000;
    /** 아이디가 없을 때도 비밀번호 비교 시간을 비슷하게 맞추려는 값 */
    private final String dummyHash;
    private final ExamFileRepository exams;
    private final String signupKey;
    private final boolean signupKeyRequired;
    /** 유저의 로그인 세션 상태를 체크하기 위함 */
    private final SessionRevoker sessions;
    /** 유저 로그인 일시 차단 */
    private final LoginGuard loginGuard;

    public AdminService(AdminUserRepository users, PasswordEncoder encoder, ExamFileRepository exams,
                        @Value("${inksight.admin-key:}") String signupKey,
                        @Value("${inksight.admin-key-required:true}") boolean signupKeyRequired, SessionRevoker sessions, LoginGuard loginGuard) {
        this.signupKey = signupKey;
        this.sessions = sessions;
        this.loginGuard = loginGuard;
        // 개발용(h2, local)도 키를 정해 두면 확인한다
        this.signupKeyRequired = signupKeyRequired || !signupKey.isBlank();
        this.users = users;
        this.exams = exams;
        this.encoder = encoder;
        this.dummyHash = encoder.encode("timing-equalizer");
    }

    /** 관리자가 한 명도 없을 때만 가입 화면을 연다 */
    public boolean signupOpen() {
        return users.countByRole(AdminUser.ROLE_ADMIN) == 0;
    }

    public boolean signupKeyRequired() {
        return signupKeyRequired;
    }

    /** 첫 관리자 가입. 서버에 정해 둔 가입 키가 맞아야 한다. 이미 관리자가 있으면 막는다(동시에 두 명이 가입하지 못하게 synchronized). */
    // @Transactional을 붙이면 잠금이 풀린 뒤에 commit되어 동시 가입이 둘 다 통과한다. save()가 잠금 안에서 commit한다.
    public synchronized AdminUser signupFirst(String loginId, String password, String key, String ip) {
        if (!signupOpen()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "이미 관리자가 있습니다. 기존 관리자에게 계정 추가를 요청해 주세요.");
        }
        if (signupKeyRequired) {
            checkSignupKey(key, ip);
        }
        AdminUser u = create(loginId, password);
        log.info("첫 관리자를 만들었습니다. user_id={}", u.getId());
        return u;
    }

    private void checkSignupKey(String key, String ip) {
        if (signupKey.isBlank()) {
            throw ApiException.badRequest("서버에 관리자 가입 키가 설정되어 있지 않아 관리자를 만들 수 없습니다.");
        }
        if (!signupKeyChecks.allow(ip)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "가입 키를 여러 번 시도했습니다. 5분 뒤에 다시 시도해 주세요.");
        }
        if (key == null || !MessageDigest.isEqual(
                key.getBytes(StandardCharsets.UTF_8), signupKey.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.badRequest("관리자 가입 키가 맞지 않습니다.");
        }
    }

    /** 로그인한 관리자가 새 관리자를 추가한다 */
    public synchronized AdminUser add(String loginId, String password) {
        return create(loginId, password);
    }

    /**
     * 다른 관리자를 지운다. 자기 자신은 지울 수 없으므로 관리자는 늘 한 명 이상 남는다.
     * synchronized + 요청자 확인: 두 관리자가 동시에 서로를 지워도 한 명만 지워진다.
     */
    public synchronized AdminUser delete(String actorId, Long targetId) {
        AdminUser actor = users.findByEmail(actorId).filter(x -> AdminUser.ROLE_ADMIN.equals(x.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "관리자 로그인이 필요합니다."));
        AdminUser target = users.findById(targetId).filter(x -> AdminUser.ROLE_ADMIN.equals(x.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "관리자를 찾을 수 없습니다."));
        if (target.getId().equals(actor.getId())) {
            throw ApiException.badRequest("자기 계정은 지울 수 없습니다.");
        }
        // 계정을 지우면 그 사람의 검사도 DB에서 함께 지워진다(fk_exam_user on delete cascade)
        if (exams.countIncludingDeletedByUserId(target.getId()) > 0) {
            throw ApiException.conflict("이 계정으로 만든 검사가 있어 지울 수 없습니다. 그 계정으로 로그인해 검사를 지우고 휴지통도 비워 주세요.");
        }
        users.delete(target);
        return target;
    }

    private AdminUser create(String loginId, String password) {
        if (users.existsByEmail(loginId)) {
            throw ApiException.conflict("이미 쓰고 있는 아이디입니다.");
        }
        AdminUser u = new AdminUser();
        u.setRole(AdminUser.ROLE_ADMIN);
        u.setEmail(loginId);
        u.setPassword(encoder.encode(password));
        return users.save(u);
    }

    /** 관리자 로그인 */
    public AdminUser authenticate(String loginId, String password, String ip) {
        return authenticate(loginId, password, AdminUser.ROLE_ADMIN, ip);
    }

    /**
     * 아이디와 비밀번호가 맞고 역할이 같으면 계정을 돌려준다. 틀리면 이유를 구분하지 않고 같은 문구로 알린다.
     * 잠금은 세 가지 기준으로 건다. (아이디, IP) 조합 5번, 한 IP 20번, 한 아이디 50번을 틀리면 5분 동안 막는다.
     * 조합 기준이라 남이 다른 IP에서 일부러 틀려도 본인은 잠기지 않는다.
     */
    public AdminUser authenticate(String loginId, String password, String role, String ip) {
        String addr = ip == null || ip.isBlank() ? "unknown" : ip;
        // MySQL은 대소문자·끝 공백을 무시하고 계정을 찾으므로, 잠금 키도 같게 맞춰야 표기를 바꿔 한도를 피하지 못한다
        String account = accountKey(role, loginId);
        String pair = account + "|" + addr;
        // 비교하기 전에 시도를 먼저 센다. 비교한 뒤에 세면 동시에 보낸 요청이 모두 한도를 통과한다
        if (!reserve(pair, addr, account)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "로그인을 여러 번 실패했습니다. 5분 뒤에 다시 시도해 주세요.");
        }
        AdminUser u = users.findByEmail(loginId).filter(x -> role.equals(x.getRole())).orElse(null);
        boolean ok = encoder.matches(password, u == null ? dummyHash : u.getPassword());
        // 로그에는 입력한 아이디를 적지 않는다. 임상심리사는 이메일이고, 아이디 칸에 비밀번호를 잘못 넣기도 한다
        Long userId = u == null ? null : u.getId();
        if (u == null || !ok) {
            boolean locked = pairs.failed(pair) | ips.failed(addr) | accounts.failed(account);
            log.warn("로그인 실패{} role={} user_id={} ip={}", locked ? "(5분 잠금)" : "", role, userId, addr);
            throw new ApiException(HttpStatus.UNAUTHORIZED,
                    AdminUser.ROLE_USER.equals(role) ? "이메일 또는 비밀번호가 맞지 않습니다." : "아이디 또는 비밀번호가 맞지 않습니다.");
        }
        pairs.clear(pair);
        accounts.clear(account);
        ips.release(addr); // IP의 지난 실패는 남기고 이번 시도만 뺀다
        log.info("로그인 성공 role={} user_id={} ip={}", role, userId, addr);
        return u;
    }

    /** 이 계정의 로그인 잠금을 푼다. 여러 계정을 돌려 가며 틀리는 것을 막는 IP 잠금은 그대로 둔다 */
    public void unlock(String loginId, String role) {
        String account = accountKey(role, loginId);
        accounts.clear(account);
        pairs.map.keySet().removeIf(k -> k.startsWith(account + "|"));
    }

    private static String accountKey(String role, String loginId) {
        return role + ":" + loginId.strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** 세 기준 모두에 시도 하나를 잡는다. 하나라도 잠겨 있으면 잡은 것을 돌려놓고 false */
    private boolean reserve(String pair, String addr, String account) {
        if (!pairs.tryAcquire(pair)) {
            return false;
        }
        if (!ips.tryAcquire(addr)) {
            pairs.release(pair);
            return false;
        }
        if (!accounts.tryAcquire(account)) {
            pairs.release(pair);
            ips.release(addr);
            return false;
        }
        return true;
    }

    /** 로그인한 관리자가 자기 비밀번호를 바꾼다. 지금 비밀번호가 맞아야 한다. */
    @Transactional
    public void changePassword(String loginId, String currentPassword, String newPassword) {
        AdminUser u = users.findByEmail(loginId).filter(x -> AdminUser.ROLE_ADMIN.equals(x.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "관리자 로그인이 필요합니다."));
        if (!passwordChecks.allow(u.getEmail())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "비밀번호 확인을 여러 번 시도했습니다. 5분 뒤에 다시 시도해 주세요.");
        }
        if (!encoder.matches(currentPassword, u.getPassword())) {
            throw ApiException.badRequest("지금 비밀번호가 맞지 않습니다.");
        }
        if (currentPassword.equals(newPassword)) {
            throw ApiException.badRequest("지금 비밀번호와 다른 비밀번호를 입력해 주세요.");
        }
        u.setPassword(encoder.encode(newPassword));
        users.save(u);
    }

    public List<AdminDtos.AdminItem> list(String role) {

        return users.findAllByRoleOrderByIdAsc(role.equals(AdminUser.ROLE_ADMIN) ? AdminUser.ROLE_ADMIN : AdminUser.ROLE_USER).stream()
                .map(u -> new AdminDtos.AdminItem(u.getId(), u.getEmail(), u.getRole(), FMT.format(u.getEnrollAt())
                    , sessions.isLoggedIn(u.getEmail()), loginGuard.isGuarded(u.getEmail())))
                .toList();
    }

    /** 임상심리사의 새 로그인을 정한 시간 동안 막는다. 이미 로그인한 세션은 유지된다 */
    public AdminDtos.GuardResult guardLogin(String actorId, String loginId, int minutes) {
        AdminUser u = findClinician(loginId);
        Instant until = loginGuard.guard(u.getEmail(), Duration.ofMinutes(minutes));
        log.info("로그인을 제한했습니다. by={} user_id={} minutes={}", actorId, u.getId(), minutes);
        return new AdminDtos.GuardResult(u.getEmail(), until);
    }

    /** 로그인 제한을 바로 푼다 */
    public void releaseLogin(String actorId, String loginId) {
        AdminUser u = findClinician(loginId);
        loginGuard.release(u.getEmail());
        log.info("로그인 제한을 풀었습니다. by={} user_id={}", actorId, u.getId());
    }

    /** 지금 있는 모든 임상심리사의 새 로그인을 막는다. 관리자는 막지 않는다 */
    public AdminDtos.GuardAllResult guardAllLogins(String actorId, int minutes) {
        List<String> loginIds = users.findAllByRoleOrderByIdAsc(AdminUser.ROLE_USER).stream()
            .map(AdminUser::getEmail).toList();
        Instant until = loginGuard.guardAll(loginIds, Duration.ofMinutes(minutes));
        log.info("모든 임상심리사의 로그인을 제한했습니다. by={} count={} minutes={}", actorId, loginIds.size(), minutes);
        return new AdminDtos.GuardAllResult(loginIds.size(), until);
    }

    public void releaseAllLogins(String actorId) {
        loginGuard.releaseAll();
        log.info("모든 로그인 제한을 풀었습니다. by={}", actorId);
    }

    private AdminUser findClinician(String loginId) {
        return users.findByEmail(loginId).filter(x -> AdminUser.ROLE_USER.equals(x.getRole()))
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "임상심리사 계정을 찾을 수 없습니다."));
    }

    int trackedFailures() {
        return pairs.map.size();
    }

    /** 키별 실패 기록. max번 틀리면 LOCK 동안 막는다. */
    private final class Tracker {
        private final int max;
        final Map<String, Failures> map = new ConcurrentHashMap<>();

        Tracker(int max) {
            this.max = max;
        }

        /** 시도 하나를 미리 센다. 잠겨 있으면 세지 않고 false. max번째 시도를 잡으면서 잠근다 */
        boolean tryAcquire(String key) {
            prune();
            boolean[] acquired = {false};
            map.compute(key, (k, old) -> {
                Instant now = Instant.now();
                Failures n = old == null || old.expired(now) ? new Failures() : old;
                if (n.lockedUntil == null) {
                    acquired[0] = true;
                    if (++n.count >= max) {
                        n.lockedUntil = now.plus(LOCK);
                    }
                }
                return n;
            });
            return acquired[0];
        }

        /** 실패로 끝난 시도. 실패 횟수를 기억하는 기간은 마지막 실패부터 잰다. 잠겨 있으면 true */
        boolean failed(String key) {
            Failures n = map.computeIfPresent(key, (k, f) -> {
                f.lastAt = Instant.now();
                return f;
            });
            return n != null && n.lockedUntil != null;
        }

        /** 실패가 아니었던 시도를 뺀다 */
        void release(String key) {
            map.computeIfPresent(key, (k, f) -> {
                if (--f.count < max) {
                    f.lockedUntil = null;
                }
                return f.count > 0 ? f : null;
            });
        }

        void clear(String key) {
            map.remove(key);
        }

        /** 상한을 넘으면 지난 기록부터 지우고, 그래도 넘으면 오래된 것부터 지운다. */
        private void prune() {
            if (map.size() < maxTracked) {
                return;
            }
            Instant now = Instant.now();
            map.values().removeIf(f -> f.expired(now));
            if (map.size() >= maxTracked) {
                map.entrySet().stream()
                        .sorted(java.util.Comparator.comparing(e -> e.getValue().lastAt))
                        .limit(map.size() - maxTracked + 1L)
                        .map(Map.Entry::getKey).toList().forEach(map::remove);
            }
        }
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
