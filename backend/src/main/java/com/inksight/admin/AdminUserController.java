package com.inksight.admin;

import com.inksight.account.AccountService;
import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 계정 목록과 추가(로그인한 관리자만) */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {
    private final AdminService admins;
    private final SessionRevoker sessions;
    private final AccountService accounts;

    public AdminUserController(AdminService admins, SessionRevoker sessions, AccountService accounts) {
        this.admins = admins;
        this.accounts = accounts;
        this.sessions = sessions;
    }

    /** 로그인한 관리자의 비밀번호 변경. 다른 기기의 로그인은 끊고, 바꾼 이 기기는 이어 간다. */
    @PostMapping("/password")
    public AdminDtos.Me changePassword(@Valid @RequestBody AdminDtos.ChangePasswordRequest body, Authentication auth,
                                       HttpServletRequest req) {
        admins.changePassword(auth.getName(), body.currentPassword(), body.newPassword());
        sessions.revokeAll(auth.getName());
        sessions.markLogin(req.getSession(true));
        return new AdminDtos.Me(true, auth.getName());
    }

    @GetMapping
    public List<AdminDtos.AdminItem> list() {
        return admins.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body) {
        admins.add(body.loginId(), body.password());
        return admins.list();
    }

    @GetMapping("/clinicians")
    public List<AdminDtos.ClinicianItem> clinicians() {
        return accounts.clinicians();
    }

    /** 비밀번호를 잊은 임상심리사에게 임시 비밀번호를 발급한다. 응답은 저장하지 않게 한다 */
    @PostMapping("/clinicians/{id}/temp-password")
    public ResponseEntity<AdminDtos.TempPassword> tempPassword(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accounts.issueTempPassword(id));
    }
}
