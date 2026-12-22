package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 임상심리사 계정: 가입, 로그인, 비밀번호 찾기(재설정 링크 메일), 비밀번호 변경 */
@Service
public class AccountService {
    /** 같은 이메일로 비밀번호 찾기를 다시 하려면 1분 기다린다 */
    private static final Duration RESET_GAP = Duration.ofMinutes(1);
    /** 이 수를 넘으면 1분이 지난 기록을 지운다. 기록은 1분만 의미가 있어 개수는 1분 동안 들어온 요청 수를 넘지 않는다 */
    private static final int MAX_TRACKED = 1_000;

    private final AdminUserRepository users;
    private final AdminService logins;
    private final PasswordEncoder encoder;
    private final PasswordMailer mailer;
    private final ResetToken tokens;
    private final SessionRevoker sessions;
    private final String frontendUrl;
    private final Map<String, Instant> lastReset = new ConcurrentHashMap<>();

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          PasswordMailer mailer, ResetToken tokens, SessionRevoker sessions,
                          @Value("${inksight.frontend-url:${inksight.cors-origins:http://localhost:3000}}") String frontend) {
        this.users = users;
        this.logins = logins;
        this.encoder = encoder;
        this.mailer = mailer;
        this.tokens = tokens;
        this.sessions = sessions;
        this.frontendUrl = frontend.split(",")[0].trim().replaceAll("/+$", "");
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    public synchronized AdminUser signup(String email, String password, String work) {
        String id = normalize(email);
        if (users.existsByLoginId(id)) {
            throw ApiException.conflict("이미 가입한 이메일입니다. 로그인하거나 비밀번호 찾기를 이용해 주세요.");
        }
        AdminUser u = new AdminUser();
        u.setRole(AdminUser.ROLE_USER);
        u.setEmail(id);
        u.setPassword(encoder.encode(password));
        u.setWork(work == null || work.isBlank() ? null : work.trim());
        users.save(u);
        sessions.revokeAll(u.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다. 지금 세션은 컨트롤러가 다시 표시한다
        return u;
    }

    public AdminUser login(String email, String password, String ip) {
        return logins.authenticate(normalize(email), password, AdminUser.ROLE_USER, ip);
    }

    public AdminUser find(String email) {
        return users.findByEmail(normalize(email)).filter(u -> AdminUser.ROLE_USER.equals(u.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
    }

    /**
     * 가입한 이메일이면 비밀번호를 다시 정하는 링크를 메일로 보낸다. 비밀번호는 링크로 새 비밀번호를 정할 때만 바뀐다
     * (남이 이메일만 알아도 본인의 비밀번호를 지울 수 없게 한다).
     * 가입하지 않은 이메일이어도 같은 응답을 돌려줘서, 어떤 이메일이 가입했는지 알 수 없게 한다.
     */
    public void resetPassword(String email) {
        String id = normalize(email);
        Instant now = Instant.now();
        Instant last = lastReset.get(id);
        if (last != null && now.isBefore(last.plus(RESET_GAP))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 시도해 주세요. 메일은 1분에 한 번 보낼 수 있습니다.");
        }
        if (lastReset.size() > MAX_TRACKED) {
            lastReset.values().removeIf(t -> now.isAfter(t.plus(RESET_GAP))); // 기록이 계속 쌓이지 않게 지난 것은 지운다
        }
        lastReset.put(id, now);
        AdminUser u = users.findByLoginId(id).filter(x -> AdminUser.ROLE_USER.equals(x.getRole())).orElse(null);
        if (u == null) {
            return;
        }
        mailer.sendResetLink(id, frontendUrl + "/reset-password?token=" + tokens.issue(u));
    }

    /** 메일로 받은 링크의 토큰이 맞으면 새 비밀번호로 바꾸고 기존 로그인 세션을 끊는다. 같은 링크는 한 번만 쓸 수 있다. */
    @Transactional
    public void confirmReset(String token, String newPassword) {
        AdminUser u = users.findByLoginId(tokens.emailOf(token)).filter(x -> AdminUser.ROLE_USER.equals(x.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "재설정 링크가 만료되었거나 올바르지 않습니다. 비밀번호 찾기를 다시 해 주세요."));
        tokens.verify(token, u);
        u.setPassword(encoder.encode(newPassword));
        users.save(u);
        sessions.revokeAll(u.getLoginId()); // 비밀번호를 잃어버린 상황이므로 이미 열려 있는 로그인은 모두 끊는다
    }

    /** 소속 병원을 바꾼다. 비어 있으면 소속 없음으로 둔다. 다른 기기의 로그인은 그대로 둔다 */
    @Transactional
    public AdminUser updateWork(String email, String work) {
        AdminUser u = find(email);
        u.setWork(work == null || work.isBlank() ? null : work.trim());
        return users.save(u);
    }

    @Transactional
    public AdminUser changePassword(String email, String currentPassword, String newPassword) {
        AdminUser u = find(email);
        if (!encoder.matches(currentPassword, u.getPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "지금 비밀번호가 맞지 않습니다.");
        }
        if (currentPassword.equals(newPassword)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "지금 비밀번호와 다른 비밀번호를 입력해 주세요.");
        }
        u.setPassword(encoder.encode(newPassword));
        AdminUser saved = users.save(u);
        sessions.revokeAll(saved.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다. 지금 세션은 컨트롤러가 다시 표시한다
        return saved;
    }

    private static final String TEMP_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"; // 헷갈리는 0 O 1 l I 제외
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public List<AdminDtos.ClinicianItem> clinicians() {
        return users.findAllByRoleOrderByIdAsc(AdminUser.ROLE_USER).stream()
                .map(u -> new AdminDtos.ClinicianItem(u.getId(), u.getEmail(), u.getWork(),
                        DATE.format(u.getEnrollAt()), u.isUsingTempPassword()))
                .toList();
    }

    /**
     * 비밀번호를 잊은 임상심리사에게 줄 임시 비밀번호를 만든다. 이 비밀번호로 로그인하면 마이페이지에서 바로 바꾸게 한다.
     * 열려 있는 로그인은 모두 끊는다. 비밀번호는 응답으로만 알려 주고 어디에도 남기지 않는다.
     */
    @Transactional
    public AdminDtos.TempPassword issueTempPassword(long id) {
        AdminUser u = users.findById(id).filter(x -> AdminUser.ROLE_USER.equals(x.getRole()))
                .orElseThrow(() -> ApiException.notFound("임상심리사 계정을 찾을 수 없습니다."));
        String password = newTempPassword();
        u.setPassword(encoder.encode(password));
        u.setTempPassword(true);
        users.save(u);
        sessions.revokeAll(u.getEmail());
        return new AdminDtos.TempPassword(u.getEmail(), password);
    }

    /** 12자. 비밀번호 규칙(영문+숫자)을 항상 만족하도록 숫자 하나와 영문 하나를 먼저 넣는다 */
    static String newTempPassword() {
        char[] c = new char[12];
        for (int i = 0; i < c.length; i++) {
            c[i] = TEMP_CHARS.charAt(RANDOM.nextInt(TEMP_CHARS.length()));
        }
        c[RANDOM.nextInt(c.length)] = (char) ('2' + RANDOM.nextInt(8));
        int at;
        do {
            at = RANDOM.nextInt(c.length);
        } while (Character.isDigit(c[at]));
        c[at] = TEMP_CHARS.charAt(RANDOM.nextInt(49)); // 앞 49자는 영문
        return new String(c);
    }
}
