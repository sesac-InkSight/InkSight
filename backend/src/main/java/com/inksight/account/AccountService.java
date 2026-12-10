package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 임상심리사 계정: 가입, 로그인, 비밀번호 찾기(임시 비밀번호 메일), 비밀번호 변경 */
@Service
public class AccountService {
    /** 헷갈리는 글자(0/O, 1/l/I)는 뺀다 */
    private static final String LETTERS = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String DIGITS = "23456789";
    private static final int TEMP_LENGTH = 10;
    /** 같은 이메일로 비밀번호 찾기를 다시 하려면 1분 기다린다 */
    private static final Duration RESET_GAP = Duration.ofMinutes(1);

    private final AdminUserRepository users;
    private final AdminService logins;
    private final PasswordEncoder encoder;
    private final PasswordMailer mailer;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Instant> lastReset = new ConcurrentHashMap<>();

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          PasswordMailer mailer) {
        this.users = users;
        this.logins = logins;
        this.encoder = encoder;
        this.mailer = mailer;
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
        u.setLoginId(id);
        u.setPassword(encoder.encode(password));
        u.setWork(work == null || work.isBlank() ? null : work.trim());
        u.setTempPassword(false);
        return users.save(u);
    }

    public AdminUser login(String email, String password) {
        return logins.authenticate(normalize(email), password, AdminUser.ROLE_USER);
    }

    public AdminUser find(String email) {
        return users.findByLoginId(normalize(email)).filter(u -> AdminUser.ROLE_USER.equals(u.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
    }

    /**
     * 가입한 이메일이면 임시 비밀번호를 만들어 메일로 보내고 비밀번호를 바꾼다.
     * 가입하지 않은 이메일이어도 같은 응답을 돌려줘서, 어떤 이메일이 가입했는지 알 수 없게 한다.
     * 메일을 먼저 보내고 성공했을 때만 비밀번호를 바꾼다(메일이 안 가면 기존 비밀번호가 그대로 남는다).
     */
    @Transactional
    public void resetPassword(String email) {
        String id = normalize(email);
        Instant now = Instant.now();
        Instant last = lastReset.get(id);
        if (last != null && now.isBefore(last.plus(RESET_GAP))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "잠시 후 다시 시도해 주세요. 메일은 1분에 한 번 보낼 수 있습니다.");
        }
        lastReset.put(id, now);
        AdminUser u = users.findByLoginId(id).filter(x -> AdminUser.ROLE_USER.equals(x.getRole())).orElse(null);
        if (u == null) {
            return;
        }
        String temp = tempPassword();
        mailer.sendTempPassword(id, temp);
        u.setPassword(encoder.encode(temp));
        u.setTempPassword(true);
        users.save(u);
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
        u.setTempPassword(false);
        return users.save(u);
    }

    /** 영문과 숫자가 반드시 섞인 임시 비밀번호 */
    String tempPassword() {
        String all = LETTERS + DIGITS;
        char[] c = new char[TEMP_LENGTH];
        c[0] = LETTERS.charAt(random.nextInt(LETTERS.length()));
        c[1] = DIGITS.charAt(random.nextInt(DIGITS.length()));
        for (int i = 2; i < c.length; i++) {
            c[i] = all.charAt(random.nextInt(all.length()));
        }
        for (int i = c.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            char t = c[i];
            c[i] = c[j];
            c[j] = t;
        }
        return new String(c);
    }
}
