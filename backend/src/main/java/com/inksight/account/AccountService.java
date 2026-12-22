package com.inksight.account;

import com.inksight.admin.AdminDtos;
import com.inksight.admin.AdminService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.common.ApiException;
import java.security.SecureRandom;
import java.time.format.DateTimeFormatter;
import java.util.List;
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
    private final PasswordMailer mailer;

    public AccountService(AdminUserRepository users, AdminService logins, PasswordEncoder encoder,
                          SessionRevoker sessions, PasswordMailer mailer) {
        this.mailer = mailer;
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

    private static final String TEMP_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"; // 헷갈리는 0 O 1 l I 제외
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public List<AdminDtos.ClinicianItem> clinicians() {
        return users.findAllByRoleOrderByIdAsc(AdminUser.ROLE_USER).stream()
                .map(u -> new AdminDtos.ClinicianItem(u.getId(), u.getLoginId(), u.getWork(),
                        DATE.format(u.getEnrollAt()), u.isUsingTempPassword()))
                .toList();
    }

    /**
     * 비밀번호를 잊은 임상심리사의 이메일로 임시 비밀번호를 보낸다. 이 비밀번호로 로그인하면 마이페이지에서 바로 바꾸게 한다.
     * 메일을 못 보내면 아무것도 바꾸지 않는다(기존 비밀번호와 로그인이 그대로). 비밀번호는 메일 말고는 어디에도 남기지 않는다.
     */
    @Transactional
    public AdminDtos.TempPasswordSent issueTempPassword(long id) {
        AdminUser u = users.findById(id).filter(x -> AdminUser.ROLE_USER.equals(x.getRole()))
                .orElseThrow(() -> ApiException.notFound("임상심리사 계정을 찾을 수 없습니다."));
        String password = newTempPassword();
        u.setPassword(encoder.encode(password));
        u.setTempPassword(true);
        users.save(u);
        mailer.sendTempPassword(u.getLoginId(), password); // 실패하면 예외로 위 변경이 취소된다
        sessions.revokeAll(u.getLoginId());
        return new AdminDtos.TempPasswordSent(u.getLoginId());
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
