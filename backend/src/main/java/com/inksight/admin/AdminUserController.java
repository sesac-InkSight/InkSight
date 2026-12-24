package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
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
    public List<AdminDtos.AdminItem> list() {
        return admins.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body) {
        admins.add(body.loginId(), body.password());
        return admins.list();
    }
}
