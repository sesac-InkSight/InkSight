package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 관리자 계정 목록과 추가(로그인한 관리자만) */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {
    private final AdminService admins;
    private final SessionRevoker sessions;

    public AdminUserController(AdminService admins, SessionRevoker sessions) {
        this.admins = admins;
        this.sessions = sessions;
    }

    /** 로그인한 관리자의 비밀번호 변경. 다른 기기의 로그인은 끊고, 바꾼 이 기기는 이어 간다. */
    @PostMapping("/password")
    public AdminDtos.Me changePassword(@Valid @RequestBody AdminDtos.ChangePasswordRequest body, Authentication auth,
                                       HttpServletRequest req) {
        admins.changePassword(auth.getName(), body.currentPassword(), body.newPassword());
        sessions.revokeAll(auth.getName());
        sessions.markLogin(req.getSession(true));
        req.changeSessionId(); // 세션 번호를 도난당했어도 비밀번호를 바꾸면 그 번호는 더 쓸 수 없다
        return new AdminDtos.Me(true, auth.getName());
    }

    @GetMapping
    public List<AdminDtos.AdminItem> list(@RequestParam(name = "role", defaultValue = AdminUser.ROLE_ADMIN) String role) {
        return admins.list(role);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body) {
        admins.add(body.loginId(), body.password());
        return admins.list(AdminUser.ROLE_ADMIN);
    }

    /** API 호출자를 제외한 사용자 전부 강제 로그아웃 */
    @PostMapping("/logout/force/all")
    public ResponseEntity<Void> forceLogout(HttpSession session) {
        sessions.revokeAllUser();
        sessions.markLogin(session);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/logout/{loginId}/force")
    public ResponseEntity<Void> forceLogout(@PathVariable String loginId) {
        sessions.revokeAll(loginId);
        return ResponseEntity.ok().build();
    }
}
