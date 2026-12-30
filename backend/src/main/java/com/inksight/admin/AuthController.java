package com.inksight.admin;

import com.inksight.account.SessionLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 로그인·로그아웃·첫 가입. 로그인 상태는 서버 세션에 둔다. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AdminService admins;
    private final SessionLogin sessionLogin;

    public AuthController(AdminService admins, SessionLogin sessionLogin) {
        this.admins = admins;
        this.sessionLogin = sessionLogin;
    }

    /** 로그인·관리자 요청에 담을 CSRF 토큰 */
    @GetMapping("/csrf")
    public Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    @GetMapping("/me")
    public AdminDtos.Me me(Authentication auth) {
        boolean in = auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
        return new AdminDtos.Me(in, in ? auth.getName() : null);
    }

    @GetMapping("/signup-open")
    public Map<String, Boolean> signupOpen() {
        return Map.of("open", admins.signupOpen(), "keyRequired", admins.signupKeyRequired());
    }

    /** 첫 관리자 가입. 가입하면 바로 로그인된다. */
    @PostMapping("/signup")
    public AdminDtos.Me signup(@Valid @RequestBody AdminDtos.SignupRequest body, HttpServletRequest req,
                               HttpServletResponse res) {
        AdminUser u = admins.signupFirst(body.loginId(), body.password(), body.adminKey(), req.getRemoteAddr());
        return logIn(u, req, res);
    }

    @PostMapping("/login")
    public AdminDtos.Me login(@Valid @RequestBody AdminDtos.LoginRequest body, HttpServletRequest req,
                              HttpServletResponse res) {
        AdminUser u = admins.authenticate(body.loginId(), body.password(), req.getRemoteAddr());
        return logIn(u, req, res);
    }

    @PostMapping("/logout")
    public AdminDtos.Me logout(HttpServletRequest req) {
        SecurityContextHolder.clearContext();
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return new AdminDtos.Me(false, null);
    }

    private AdminDtos.Me logIn(AdminUser u, HttpServletRequest req, HttpServletResponse res) {
        sessionLogin.logIn(u, req, res);
        return new AdminDtos.Me(true, u.getEmail());
    }
}
