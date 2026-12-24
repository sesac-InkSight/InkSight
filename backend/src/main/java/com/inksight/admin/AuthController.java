package com.inksight.admin;

import com.inksight.account.SessionRevoker;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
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
    private final SecurityContextRepository contextRepository;

    private final SessionRevoker sessions;
    private final CsrfTokenRepository csrfTokenRepository;

    public AuthController(AdminService admins, SecurityContextRepository contextRepository, SessionRevoker sessions, CsrfTokenRepository csrfTokenRepository) {
        this.admins = admins;
        this.sessions = sessions;
        this.contextRepository = contextRepository;
        this.csrfTokenRepository = csrfTokenRepository;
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
        return Map.of("open", admins.signupOpen());
    }

    /** 첫 관리자 가입. 가입하면 바로 로그인된다. */
    @PostMapping("/signup")
    public AdminDtos.Me signup(@Valid @RequestBody AdminDtos.SignupRequest body, HttpServletRequest req,
                               HttpServletResponse res) {
        AdminUser u = admins.signupFirst(body.loginId(), body.password());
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
        var auth = UsernamePasswordAuthenticationToken.authenticated(u.getEmail(), null,
                List.of(new SimpleGrantedAuthority("ROLE_" + u.getRole())));
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        // 세션 고정 공격을 막으려고 로그인할 때 세션 번호를 바꾼다
        sessions.markLogin(req.getSession(true)); // 비밀번호를 바꾼 뒤 다른 기기의 로그인을 끊을 때 기준이 되는 시각
        req.changeSessionId();
        contextRepository.saveContext(ctx, req, res);
        csrfTokenRepository.saveToken(csrfTokenRepository.generateToken(req), req, res);
        return new AdminDtos.Me(true, u.getEmail());
    }
}
