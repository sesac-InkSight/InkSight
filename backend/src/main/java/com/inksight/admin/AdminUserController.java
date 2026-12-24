package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 계정 목록·추가·삭제(로그인한 관리자만) */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUserController {
    private static final Logger log = LoggerFactory.getLogger(AdminUserController.class);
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
        return new AdminDtos.Me(true, auth.getName());
    }

    @GetMapping
    public List<AdminDtos.AdminItem> list() {
        return admins.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body, Authentication auth) {
        AdminUser added = admins.add(body.loginId(), body.password());
        log.info("관리자를 추가했습니다. by={} new={}", auth.getName(), added.getEmail()); // 관리자 아이디는 영문·숫자·._-만 된다
        return admins.list();
    }

    @DeleteMapping("/{id}")
    public List<AdminDtos.AdminItem> delete(@PathVariable Long id, Authentication auth) {
        AdminUser removed = admins.delete(auth.getName(), id);
        sessions.revokeAll(removed.getEmail()); // 지운 계정으로 열려 있는 로그인을 끊는다
        log.info("관리자를 지웠습니다. by={} removed={}", auth.getName(), removed.getEmail());
        return admins.list();
    }
}
