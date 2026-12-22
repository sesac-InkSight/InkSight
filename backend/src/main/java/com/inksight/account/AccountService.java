package com.inksight.account;

import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 임상심리사 계정: 가입, 로그인, 비밀번호 변경, 소속 병원 변경 */
@Service
public class AccountService {
    private final AdminUserRepository users;
    private final AdminService logins;
    private final PasswordEncoder encoder;
    private final SessionRevoker sessions;

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          SessionRevoker sessions) {
        this.users = users;
        this.logins = logins;
        this.encoder = encoder;
        this.sessions = sessions;
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    @Transactional
    public synchronized AdminUser signup(String email, String password, String work) {
        String id = normalize(email);
        if (users.existsByLoginId(id)) {
            throw ApiException.conflict("이미 가입한 이메일입니다. 로그인해 주세요.");
        }
        AdminUser u = new AdminUser();
        u.setRole(AdminUser.ROLE_USER);
        u.setLoginId(id);
        u.setPassword(encoder.encode(password));
        u.setWork(work == null || work.isBlank() ? null : work.trim());
        u.setTempPassword(false);
        users.save(u);
        sessions.revokeAll(u.getLoginId()); // 다른 기기에서 열려 있는 로그인을 끊는다. 지금 세션은 컨트롤러가 다시 표시한다
        return u;
    }

    public AdminUser login(String email, String password, String ip) {
        return logins.authenticate(normalize(email), password, AdminUser.ROLE_USER, ip);
    }

    public AdminUser find(String email) {
        return users.findByLoginId(normalize(email)).filter(u -> AdminUser.ROLE_USER.equals(u.getRole()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."));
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
        u.setTempPassword(false);
        AdminUser saved = users.save(u);
        sessions.revokeAll(saved.getLoginId()); // 다른 기기에서 열려 있는 로그인을 끊는다. 지금 세션은 컨트롤러가 다시 표시한다
        return saved;
    }
}
