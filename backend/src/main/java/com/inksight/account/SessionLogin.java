package com.inksight.account;

import com.inksight.admin.AdminUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Component;

import java.util.List;

/** 확인을 마친 계정을 서버 세션에 로그인시킨다. 임상심리사와 관리자가 같이 쓴다 */
@Component
public class SessionLogin {
    private final SecurityContextRepository contextRepository;
    private final SessionRevoker sessions;
    private final CsrfTokenRepository csrfTokens;
    private final RememberMe rememberMe;

    public SessionLogin(SecurityContextRepository contextRepository, SessionRevoker sessions, CsrfTokenRepository csrfTokens, RememberMe rememberMe) {
        this.contextRepository = contextRepository;
        this.sessions = sessions;
        this.csrfTokens = csrfTokens;
        this.rememberMe = rememberMe;
    }

    public void logIn(AdminUser u, HttpServletRequest req, HttpServletResponse res) {
        startSession(u, req, res);
        csrfTokens.saveToken(csrfTokens.generateToken(req), req, res);
        rememberMe.forget(req, res); // 이 브라우저에 남은 이전 자동 로그인을 끈다
    }

    public void startSession(AdminUser u, HttpServletRequest req, HttpServletResponse res) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(u.getEmail(), null,
            List.of(new SimpleGrantedAuthority("ROLE_" + u.getRole())));
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        sessions.markLogin(req.getSession(true), u.getEmail()); // 비밀번호를 바꾼 뒤 다른 기기의 로그인을 끊을 때 기준이 되는 시각
        req.changeSessionId(); // 세션 고정 공격을 막으려고 로그인할 때 세션 번호를 바꾼다
        contextRepository.saveContext(ctx, req, res);
    }
}
