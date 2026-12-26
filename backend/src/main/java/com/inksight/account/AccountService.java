package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import com.inksight.common.RateLimiter;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

/** 임상심리사 계정: 가입, 로그인, 비밀번호 찾기(재설정 링크 메일), 비밀번호 변경 */
@Service
public class AccountService {
    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    // 열려 있는 세션으로 지금 비밀번호를 계속 맞춰 보지 못하게 한다. 비밀번호 변경과 탈퇴를 합쳐서 센다
    private final RateLimiter passwordChecks = new RateLimiter(5, Duration.ofMinutes(5));
    private final AdminUserRepository users;
    private final AdminService logins;
    private final PasswordEncoder encoder;
    private final PasswordMailer mailer;
    private final ResetToken tokens;
    private final SessionRevoker sessions;
    private final String frontendUrl;
    private final ExamFileRepository exams;
    private final ExamStorage storage;
    // 남의 메일함에 재설정 메일을 쏟아붓지 못하게, 같은 이메일은 1분에 한 번이고 1시간에 5번까지다
    private final RateLimiter resetPerMinute = new RateLimiter(1, Duration.ofMinutes(1));
    private final RateLimiter resetPerHour = new RateLimiter(5, Duration.ofHours(1));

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

    // @Transactional을 붙이면 잠금이 풀린 뒤에 commit되어 동시 가입이 둘 다 중복 확인을 통과한다. save()가 잠금 안에서 commit한다.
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
        return users.findByEmail(normalize(email)).filter(u -> AdminUser.ROLE_USER.equals(u.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
    }

    /**
     * 가입한 이메일이면 비밀번호를 다시 정하는 링크를 메일로 보낸다. 비밀번호는 링크로 새 비밀번호를 정할 때만 바뀐다
     * (남이 이메일만 알아도 본인의 비밀번호를 지울 수 없게 한다).
     * 가입하지 않은 이메일이어도 같은 응답을 돌려줘서, 어떤 이메일이 가입했는지 알 수 없게 한다.
     */
    public void resetPassword(String email) {
        mailer.checkAvailable(); // 사용자를 찾기 전에 확인해야 모든 이메일이 같은 답을 받는다
        String id = normalize(email);
        if (!resetPerMinute.allow(id) || !resetPerHour.allow(id)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "메일 요청이 너무 잦습니다. 잠시 후 다시 시도해 주세요.");
        }
        AdminUser u = users.findByEmail(id).filter(x -> AdminUser.ROLE_USER.equals(x.getRole())).orElse(null);
        if (u == null) {
            return;
        }
        mailer.sendResetLink(id, frontendUrl + "/reset-password?token=" + tokens.issue(u));
    }

    /** 메일로 받은 링크의 토큰이 맞으면 새 비밀번호로 바꾸고 기존 로그인 세션을 끊는다. 같은 링크는 한 번만 쓸 수 있다. */
    @Transactional
    public void confirmReset(String token, String newPassword) {
        AdminUser u = users.findByEmail(tokens.emailOf(token)).filter(x -> AdminUser.ROLE_USER.equals(x.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "재설정 링크가 만료되었거나 올바르지 않습니다. 비밀번호 찾기를 다시 해 주세요."));
        tokens.verify(token, u);
        u.setPassword(encoder.encode(newPassword));
        users.save(u);
        sessions.revokeAll(u.getEmail()); // 비밀번호를 잃어버린 상황이므로 이미 열려 있는 로그인은 모두 끊는다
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
        checkCurrentPassword(u, currentPassword);
        if (currentPassword.equals(newPassword)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "지금 비밀번호와 다른 비밀번호를 입력해 주세요.");
        }
        u.setPassword(encoder.encode(newPassword));
        AdminUser saved = users.save(u);
        sessions.revokeAll(saved.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다. 지금 세션은 컨트롤러가 다시 표시한다
        return saved;
    }

    private void checkCurrentPassword(AdminUser u, String password) {
        if (!passwordChecks.allow(u.getEmail())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "비밀번호 확인을 여러 번 시도했습니다. 5분 뒤에 다시 시도해 주세요.");
        }
        if (!encoder.matches(password, u.getPassword())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "지금 비밀번호가 맞지 않습니다.");
        }
    }

    /** 비밀번호가 일치하면 회원 탈퇴 진행 */
    @Transactional
    public void withdraw(String email, String password) {
        AdminUser u = find(email);
        checkCurrentPassword(u, password);

        // 로컬 파일 리스트
        List<String> fileNameList = exams.findByUserId(u.getId()).stream().map(ExamFile::getFileName).toList();

        // 유저 삭제
        users.delete(u);
        sessions.revokeAll(u.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다.

        // 파일은 DB 삭제가 커밋된 뒤에 지운다. 롤백됐는데 원본 파일만 없어지는 일을 막기 위해서다
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String f : fileNameList) {
                    try {
                        storage.delete(f);
                    } catch (RuntimeException e) {
                        // 계정은 이미 지워졌다. 남은 파일은 암호화되어 있고 목록에 나오지 않는다
                        log.warn("탈퇴한 계정 {}의 기록 파일을 지우지 못했습니다", u.getId(), e);
                    }
                }
            }
        });
    }
}
