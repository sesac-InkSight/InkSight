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

    public RememberMeFilter(RememberMe rememberMe, AccountService accounts, SessionLogin sessionLogin) {
        this.rememberMe = rememberMe;
        this.accounts = accounts;
        this.sessionLogin = sessionLogin;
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
            if (AdminUser.ROLE_USER.equals(u.getRole())) { // 관리자는 자동 로그인하지 않는다
                sessionLogin.startSession(u, req, res);
            }
        } catch (ApiException e) {
            rememberMe.forget(req, res); // 없어진 계정
        }
    }
}
