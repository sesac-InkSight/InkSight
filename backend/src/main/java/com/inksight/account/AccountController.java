package com.inksight.account;

import com.inksight.admin.AdminUser;
import com.inksight.common.ApiException;
import com.inksight.common.RateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

/**
 * 임상심리사 회원가입·로그인·비밀번호 변경·소속 병원 변경. 로그인 상태는 관리자와 같은 서버 세션을 쓴다.
 * 요청에는 CSRF 토큰(GET /api/account/csrf)이 필요하다.
 */
@RestController
@RequestMapping("/api/account")
public class AccountController {
    private static final String ROLE = "ROLE_" + AdminUser.ROLE_USER;

    private final AccountService accounts;
    private final SecurityContextRepository contextRepository;
    private final SessionRevoker sessions;
    // 계정을 계속 만들어 계정별 AI 사용 한도를 피하지 못하게 한다. 한 병원이 같은 IP를 쓸 수 있어 설정으로 늘릴 수 있다
    private final RateLimiter signupsPerIp;
    // 한 곳에서 여러 계정으로 재설정 메일을 보내 메일 발송 한도를 써 버리지 못하게 한다
    private final RateLimiter resetsPerIp = new RateLimiter(10, Duration.ofHours(1));

    public AccountController(AccountService accounts, SecurityContextRepository contextRepository,
                             SessionRevoker sessions,
                             @Value("${inksight.signup-limit-per-ip:10}") int signupLimit) {
        this.signupsPerIp = new RateLimiter(signupLimit, Duration.ofHours(1));
        this.accounts = accounts;
        this.sessions = sessions;
        this.contextRepository = contextRepository;
    }

    /** 처음 csrf 통과를 위한 쿠키 발급 */
    @GetMapping("/csrf")
    public CsrfToken csrf(CsrfToken csrf) {
        return csrf;
    }

    @GetMapping("/me")
    public AccountDtos.Me me(Authentication auth) {
        if (!isUser(auth)) {
            return AccountDtos.Me.out();
        }
        try {
            return toMe(accounts.find(auth.getName()));
        } catch (ApiException e) {
            return AccountDtos.Me.out();
        }
    }

    /** 가입하면 바로 로그인된다 */
    @PostMapping("/signup")
    public AccountDtos.Me signup(@Valid @RequestBody AccountDtos.SignupRequest body, HttpServletRequest req,
                                 HttpServletResponse res) {
        if (!signupsPerIp.allow(req.getRemoteAddr())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "가입 요청이 너무 많습니다. 1시간 뒤에 다시 시도해 주세요.");
        }
        AdminUser u = accounts.signup(body.email(), body.password(), body.work());
        return logIn(u, req, res);
    }

    @PostMapping("/login")
    public AccountDtos.Me login(@Valid @RequestBody AccountDtos.LoginRequest body, HttpServletRequest req,
                                HttpServletResponse res) {
        AdminUser u = accounts.login(body.email(), body.password(), req.getRemoteAddr());
        return logIn(u, req, res);
    }

    @PostMapping("/logout")
    public AccountDtos.Me logout(HttpServletRequest req) {
        SecurityContextHolder.clearContext();
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return AccountDtos.Me.out();
    }

    /** 비밀번호 찾기: 가입 여부와 상관없이 같은 문구로 답한다 */
    @PostMapping("/password/reset")
    public AccountDtos.Message reset(@Valid @RequestBody AccountDtos.ResetRequest body, HttpServletRequest req) {
        if (!resetsPerIp.allow(req.getRemoteAddr())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "메일 요청이 너무 잦습니다. 잠시 후 다시 시도해 주세요.");
        }
        accounts.resetPassword(body.email());
        return new AccountDtos.Message("가입한 이메일이면 비밀번호 재설정 링크를 보냈습니다. 메일함(스팸함 포함)을 확인해 주세요.");
    }

    /** 메일의 링크로 들어와 새 비밀번호를 정한다. 같은 링크는 한 번만 쓸 수 있다 */
    @PostMapping("/password/reset/confirm")
    public AccountDtos.Message confirmReset(@Valid @RequestBody AccountDtos.ConfirmResetRequest body) {
        accounts.confirmReset(body.token(), body.newPassword());
        return new AccountDtos.Message("비밀번호를 바꿨습니다. 새 비밀번호로 로그인해 주세요.");
    }

    /** 로그인한 임상심리사의 비밀번호 변경 */
    @PostMapping("/password")
    public AccountDtos.Me changePassword(@Valid @RequestBody AccountDtos.ChangePasswordRequest body,
                                         Authentication auth, HttpServletRequest req) {
        if (!isUser(auth)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
        AdminUser u = accounts.changePassword(auth.getName(), body.currentPassword(), body.newPassword());
        sessions.markLogin(req.getSession(true)); // 비밀번호를 바꾼 이 기기의 로그인은 이어 간다
        return toMe(u);
    }

    /** 로그인한 임상심리사의 소속 병원 변경 */
    @PutMapping("/work")
    public AccountDtos.Me updateWork(@Valid @RequestBody AccountDtos.WorkRequest body, Authentication auth) {
        if (!isUser(auth)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
        return toMe(accounts.updateWork(auth.getName(), body.work()));
    }

    @DeleteMapping("/withdraw")
    public AccountDtos.Me withdraw(@Valid @RequestBody AccountDtos.WithdrawRequest body, Authentication auth, HttpServletRequest req) {
        if (!isUser(auth)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }

        accounts.withdraw(auth.getName(), body.password());

        SecurityContextHolder.clearContext();
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }

        return AccountDtos.Me.out();
    }

    private static boolean isUser(Authentication auth) {
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> ROLE.equals(a.getAuthority()));
    }

    private static AccountDtos.Me toMe(AdminUser u) {
        return new AccountDtos.Me(true, u.getEmail(), u.getWork());
    }

    private AccountDtos.Me logIn(AdminUser u, HttpServletRequest req, HttpServletResponse res) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(u.getEmail(), null,
                List.of(new SimpleGrantedAuthority(ROLE)));
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        // 세션 고정 공격을 막으려고 로그인할 때 세션 번호를 바꾼다
        sessions.markLogin(req.getSession(true));
        req.changeSessionId();
        contextRepository.saveContext(ctx, req, res);
        return toMe(u);
    }
}
