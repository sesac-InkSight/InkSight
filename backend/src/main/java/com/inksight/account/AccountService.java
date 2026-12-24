package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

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
    private final ExamFileRepository exams;
    private final ExamStorage storage;
    private final Map<String, Instant> lastReset = new ConcurrentHashMap<>();

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          PasswordMailer mailer, ResetToken tokens, SessionRevoker sessions,
                          @Value("${inksight.frontend-url:${inksight.cors-origins:http://localhost:3000}}") String frontend, ExamFileRepository exams, ExamStorage storage) {
        this.users = users;
        this.logins = logins;
        this.encoder = encoder;
        this.mailer = mailer;
        this.tokens = tokens;
        this.sessions = sessions;
        this.frontendUrl = frontend.split(",")[0].trim().replaceAll("/+$", "");
        this.exams = exams;
        this.storage = storage;
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    public synchronized AdminUser signup(String email, String password, String work) {
        String id = normalize(email);
        if (users.existsByEmail(id)) {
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
        return findUser(email)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
    }

    /** 이메일로 임상심리사 계정만 찾는다(관리자 계정은 없는 것으로 본다) */
    private Optional<AdminUser> findUser(String email) {
        return users.findByEmail(normalize(email)).filter(u -> AdminUser.ROLE_USER.equals(u.getRole()));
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
        AdminUser u = findUser(id).orElse(null);
        if (u == null) {
            return;
        }
        mailer.sendResetLink(id, frontendUrl + "/reset-password?token=" + tokens.issue(u));
    }

    /** 메일로 받은 링크의 토큰이 맞으면 새 비밀번호로 바꾸고 기존 로그인 세션을 끊는다. 같은 링크는 한 번만 쓸 수 있다. */
    @Transactional
    public void confirmReset(String token, String newPassword) {
        AdminUser u = findUser(tokens.emailOf(token))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "재설정 링크가 만료되었거나 올바르지 않습니다. 비밀번호 찾기를 다시 해 주세요."));
        tokens.verify(token, u);
        u.setPassword(encoder.encode(newPassword));
        users.save(u);
        sessions.revokeAll(u.getEmail()); // 비밀번호를 잃어버린 상황이므로 이미 열려 있는 로그인은 모두 끊는다
        logins.unlock(u.getEmail(), AdminUser.ROLE_USER); // 틀려서 잠겼던 사람이 새 비밀번호로 바로 들어올 수 있게 한다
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

    /** 비밀번호가 일치하면 회원 탈퇴 진행 */
    @Transactional
    public void withdraw(String email, String password) {
        AdminUser u = find(email);
        if (!encoder.matches(password, u.getPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "지금 비밀번호가 맞지 않습니다.");
        }

        // 로컬 파일 리스트
        List<String> fileNameList = exams.findByUserId(u.getId()).stream().map(ExamFile::getFileName).toList();

        // 유저 삭제
        users.delete(u);
        sessions.revokeAll(u.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다.

        // 실제 로컬 파일 삭제
        for(String f : fileNameList) {
            storage.delete(f);
        }
    }
}
