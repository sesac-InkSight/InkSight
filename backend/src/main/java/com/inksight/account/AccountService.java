package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import com.inksight.common.RateLimiter;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 임상심리사 계정: 가입, 로그인, 비밀번호 찾기(재설정 링크 메일), 비밀번호 변경 */
@Service
public class AccountService {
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
    /** 가입 인증 메일의 링크를 눌러야 로그인할 수 있게 할지 */
    private final boolean emailVerification;
    // 남의 메일함에 재설정·인증 메일을 쏟아붓지 못하게, 같은 이메일은 1분에 한 번이고 1시간에 5번까지다
    private final RateLimiter resetPerMinute = new RateLimiter(1, Duration.ofMinutes(1));
    private final RateLimiter resetPerHour = new RateLimiter(5, Duration.ofHours(1));

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          PasswordMailer mailer, ResetToken tokens, SessionRevoker sessions,
                          @Value("${inksight.frontend-url:${inksight.cors-origins:http://localhost:3000}}") String frontend, ExamFileRepository exams, ExamStorage storage,
                          @Value("${inksight.email-verification:false}") boolean emailVerification) {
        this.users = users;
        this.logins = logins;
        this.encoder = encoder;
        this.mailer = mailer;
        this.tokens = tokens;
        this.sessions = sessions;
        this.frontendUrl = frontend.split(",")[0].trim().replaceAll("/+$", "");
        this.exams = exams;
        this.storage = storage;
        this.emailVerification = emailVerification;
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 가입한 계정을 돌려준다. 이메일 인증을 켰으면 인증 링크를 보내고 null을 돌려준다.
     * 이미 가입한 이메일이어도 똑같이 null이라, 어떤 이메일이 가입했는지 알 수 없다. 인증하지 않은 계정은 새로 가입한 내용으로 바꾼다.
     */
    // @Transactional을 붙이면 잠금이 풀린 뒤에 commit되어 동시 가입이 둘 다 중복 확인을 통과한다. save()가 잠금 안에서 commit한다.
    public synchronized AdminUser signup(String email, String password, String work) {
        String id = normalize(email);
        if (emailVerification) {
            mailer.checkAvailable();
            checkMailLimit(id);
        }
        String hash = encoder.encode(password); // 이미 가입한 이메일도 똑같이 계산해 응답 시간을 맞춘다
        AdminUser u = users.findByEmail(id).orElseGet(AdminUser::new);
        if (u.getId() != null && !u.isEmailPending()) {
            if (emailVerification) {
                return null;
            }
            throw ApiException.conflict("이미 가입한 이메일입니다. 로그인하거나 비밀번호 찾기를 이용해 주세요.");
        }
        u.setRole(AdminUser.ROLE_USER);
        u.setEmail(id);
        u.setPassword(hash);
        u.setEmailPending(emailVerification);
        u.setWork(work == null || work.isBlank() ? null : work.trim());
        u.setTermsAgreedAt(java.time.LocalDateTime.now()); // 동의하지 않은 요청은 SignupRequest 검사에서 거절한다
        users.save(u);
        if (emailVerification) {
            sendVerifyLink(u);
            return null;
        }
        return u;
    }

    private void sendVerifyLink(AdminUser u) {
        mailer.sendVerifyLink(u.getEmail(), frontendUrl + "/login?verify=" + tokens.issueVerify(u));
    }

    private void checkMailLimit(String email) {
        if (!mailAllowed(email)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "메일 요청이 너무 잦습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    private boolean mailAllowed(String email) {
        return resetPerMinute.allow(email) && resetPerHour.allow(email);
    }

    /**
     * 이메일 인증이 끝난 계정인지 확인한다. 비밀번호가 맞은 뒤에 부른다. 인증 링크로 들어왔으면 여기서 인증을 끝낸다.
     * 링크만으로 끝내지 않는 것은, 남이 내 이메일로 가입한 뒤 내가 모르고 링크를 눌러 그 사람의 비밀번호로 열리는 일을 막기 위해서다.
     */
    public void requireVerified(AdminUser u, String verifyToken) {
        if (!emailVerification || !u.isEmailPending()) {
            return;
        }
        if (tokens.verifiesEmail(verifyToken, u)) {
            u.setEmailPending(false);
            users.save(u);
            return;
        }
        boolean sent = mailAllowed(u.getEmail());
        if (sent) {
            sendVerifyLink(u);
        }
        // 403이면 화면이 CSRF 토큰 문제로 보고 한 번 더 보낸다
        throw ApiException.badRequest(sent
                ? "이메일 인증이 필요합니다. 인증 링크를 새로 보냈으니 메일함(스팸함 포함)을 확인해 주세요."
                : "이메일 인증이 필요합니다. 이미 보낸 인증 메일의 링크를 눌러 주세요.");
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
        mailer.checkAvailable(); // 사용자를 찾기 전에 확인해야 모든 이메일이 같은 답을 받는다
        String id = normalize(email);
        checkMailLimit(id);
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
                .orElseThrow(ResetToken::invalid);
        tokens.verify(token, u);
        u.setPassword(encoder.encode(newPassword));
        u.setEmailPending(false); // 메일의 링크를 눌렀으니 본인 이메일이다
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

        // 유저를 지우면 조회할 수 없으므로 검사 목록을 먼저 읽는다
        List<ExamFile> files = exams.findAllIncludingDeletedByUserId(u.getId());

        // 유저 삭제
        users.delete(u);
        sessions.revokeAll(u.getEmail()); // 다른 기기에서 열려 있는 로그인을 끊는다.

        // 로컬 파일은 커밋된 뒤에 지워진다
        files.forEach(f -> storage.deleteAfterCommit(f.getId(), f.getFileName()));
    }
}
