package com.inksight.account;

import com.inksight.admin.AdminUser;
import com.inksight.common.ApiException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 세션이 없고 자동 로그인 쿠키가 있으면 세션을 다시 만든다 */
public class RememberMeFilter extends OncePerRequestFilter {
    private final RememberMe rememberMe;
    private final AccountService accounts;
    private final SessionLogin sessionLogin;
    private final LoginGuard loginGuard;

    public RememberMeFilter(RememberMe rememberMe, AccountService accounts, SessionLogin sessionLogin, LoginGuard loginGuard) {
        this.rememberMe = rememberMe;
        this.accounts = accounts;
        this.sessionLogin = sessionLogin;
        this.loginGuard = loginGuard;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
        throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            rememberMe.findLoginId(req).ifPresent(loginId -> restore(loginId, req, res));
        }
        chain.doFilter(req, res);
    }

    private void restore(String loginId, HttpServletRequest req, HttpServletResponse res) {
        try {
            AdminUser u = accounts.find(loginId);
            // 관리자는 자동 로그인하지 않는다. 로그인이 제한된 동안에도 하지 않되, 쿠키는 남겨 제한이 풀리면 다시 쓴다
            if (AdminUser.ROLE_USER.equals(u.getRole()) && !loginGuard.isGuarded(u.getEmail())) {
                sessionLogin.startSession(u, req, res);
            }
        } catch (ApiException e) {
            rememberMe.forget(req, res); // 없어진 계정
        }
    }
}
