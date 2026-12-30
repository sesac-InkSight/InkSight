package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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
        sessions.markLogin(req.getSession(true), auth.getName());
        req.changeSessionId(); // 세션 번호를 도난당했어도 비밀번호를 바꾸면 그 번호는 더 쓸 수 없다
        return new AdminDtos.Me(true, auth.getName());
    }

    @GetMapping
    public List<AdminDtos.AdminItem> list(@RequestParam(name = "role", defaultValue = AdminUser.ROLE_ADMIN) String role) {
        return admins.list(role);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public List<AdminDtos.AdminItem> add(@Valid @RequestBody AdminDtos.SignupRequest body, Authentication auth) {
        AdminUser added = admins.add(body.loginId(), body.password());
        log.info("관리자를 추가했습니다. by={} new={}", auth.getName(), added.getEmail()); // 관리자 아이디는 영문·숫자·._-만 된다
        return admins.list(AdminUser.ROLE_ADMIN);
    }

    @DeleteMapping("/{id}")
    public List<AdminDtos.AdminItem> delete(@PathVariable Long id, Authentication auth) {
        AdminUser removed = admins.delete(auth.getName(), id);
        sessions.revokeAll(removed.getEmail()); // 지운 계정으로 열려 있는 로그인을 끊는다
        log.info("관리자를 지웠습니다. by={} removed={}", auth.getName(), removed.getEmail());
        return admins.list(AdminUser.ROLE_ADMIN);
    }

    /** API 호출자를 제외한 사용자 전부 강제 로그아웃 */
    @PostMapping("/logout/force/all")
    public ResponseEntity<Void> forceLogout(HttpSession session, Authentication auth) {
        sessions.revokeAllUser();
        sessions.markLogin(session, auth.getName());
        log.info("사용자를 전부 강제 로그아웃 했습니다. by={}", auth.getName());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/logout/{loginId}/force")
    public ResponseEntity<Void> forceLogout(@PathVariable String loginId, Authentication auth) {
        sessions.revokeAll(loginId);
        log.info("사용자를 강제 로그아웃 했습니다. by={} loginId={}", auth.getName(), loginId);
        return ResponseEntity.ok().build();
    }

    /** 정한 시간 동안 새 로그인을 막는다. 강제 로그아웃과는 별개다 */
    @PostMapping("/guard/{loginId}")
    public AdminDtos.GuardResult guard(@PathVariable String loginId,
                                       @Valid @RequestBody AdminDtos.GuardRequest body, Authentication auth) {
        return admins.guardLogin(auth.getName(), loginId, body.minutes());
    }

    /** 로그인 제한을 바로 푼다 */
    @DeleteMapping("/guard/{loginId}")
    public ResponseEntity<Void> release(@PathVariable String loginId, Authentication auth) {
        admins.releaseLogin(auth.getName(), loginId);
        return ResponseEntity.ok().build();
    }

    /** 모든 임상심리사의 새 로그인을 막는다. 이미 로그인한 세션은 유지된다 */
    @PostMapping("/guard")
    public AdminDtos.GuardAllResult guardAll(@Valid @RequestBody AdminDtos.GuardRequest body, Authentication auth) {
        return admins.guardAllLogins(auth.getName(), body.minutes());
    }

    /** 모든 로그인 제한을 푼다 */
    @DeleteMapping("/guard")
    public ResponseEntity<Void> releaseAll(Authentication auth) {
        admins.releaseAllLogins(auth.getName());
        return ResponseEntity.ok().build();
    }
}
