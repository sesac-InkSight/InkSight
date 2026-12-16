package com.inksight.account;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 무효가 된 로그인 세션(비밀번호 재설정 전에 로그인한 것)이면 세션을 없애고 로그아웃 상태로 만든다.
 * 보안 필터 체인 안에서만 돌아야 하므로 @Component로 등록하지 않고 SecurityConfig에서 만든다.
 */
public class RevokedSessionFilter extends OncePerRequestFilter {
    private final SessionRevoker revoker;

    public RevokedSessionFilter(SessionRevoker revoker) {
        this.revoker = revoker;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        HttpSession session = req.getSession(false);
        if (session != null && auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)
                && revoker.isRevoked(auth.getName(), session)) {
            session.invalidate();
            SecurityContextHolder.clearContext();
        }
        chain.doFilter(req, res);
    }
}
