package com.inksight.common;

import com.inksight.account.AccountService;
import com.inksight.account.LoginGuard;
import com.inksight.account.RememberMe;
import com.inksight.account.RememberMeFilter;
import com.inksight.account.RevokedSessionFilter;
import com.inksight.account.SessionLogin;
import com.inksight.account.SessionRevoker;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * 보안 설정. 관리자 경로(/api/admin/**)는 관리자만 쓰고, 그 밖의 기능은 로그인한 임상심리사나 관리자만 쓴다.
 * 로그인 없이 열린 것은 아래 permitAll 목록뿐이다(공지, 문의, 병원 이름 추천, 로그인·가입·비밀번호 찾기).
 *
 * <ul>
 *   <li>로그인 상태는 서버 세션(JSESSIONID 쿠키)으로 유지한다. 토큰을 브라우저 저장소에 두지 않는다.</li>
 *   <li>CSRF: 값을 바꾸는 모든 요청에 적용한다(로그인하지 않은 요청도 포함, /h2-console만 예외). 프런트(lib/api.js)는
 *       GET /api/account/csrf 응답의 토큰을 X-XSRF-TOKEN 헤더에 담는다. 화면과 서버의 도메인이 달라도 되도록 쿠키는 화면 코드가 읽지 않는다.</li>
 *   <li>비밀번호는 bcrypt 해시로 저장한다.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {
    private final AppProperties props;
    private final SessionRevoker sessionRevoker;

    public SecurityConfig(AppProperties props, SessionRevoker sessionRevoker) {
        this.props = props;
        this.sessionRevoker = sessionRevoker;
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static void writeJson(HttpServletRequest req, HttpServletResponse res, HttpStatus status, String message)
            throws IOException {
        res.setStatus(status.value());
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write(JSON.writeValueAsString(new ErrorResponse(status, message, req.getRequestURI())));
    }

    @Bean
    CsrfTokenRepository csrfTokenRepository(Environment env) {
        // CSRF 쿠키도 세션 쿠키와 같은 SameSite·Secure를 쓴다. 다르면 다른 도메인의 화면에서 쿠키가 오지 않는다
        String sameSite = env.getProperty("server.servlet.session.cookie.same-site", "lax");
        boolean secure = "true".equalsIgnoreCase(env.getProperty("server.servlet.session.cookie.secure"));
        CookieCsrfTokenRepository csrfTokens = new CookieCsrfTokenRepository();
        csrfTokens.setCookieCustomizer(cookie -> {
            cookie.sameSite(sameSite);
            if (secure) {
                cookie.secure(true);
            }
        });
        return csrfTokens;
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, CsrfTokenRepository csrfTokens
        , RememberMe rememberMe, AccountService accounts, SessionLogin sessionLogin, LoginGuard loginGuard) {
        http
                .cors(Customizer.withDefaults())
                .csrf(c -> {
                        c.csrfTokenRepository(csrfTokens);
                        // TODO : 개발에서만 예외 되도록 프로퍼티에 @Value("${spring.h2.console.enabled:false}") 같은 걸 추가해서 boolean 으로 받아 확인
                        c.ignoringRequestMatchers("/h2-console/**");
                    }
//                    c.ignoringRequestMatchers("/api/exams/**", "/api/record/**", "/api/notices/**", "/api/inquiries/**",
//                        "/api/hospitals/**", "/api/reference/**", "/h2-console/**")
                )
                .authorizeHttpRequests(a -> a
                        // 이미 확인을 통과한 연결을 서버가 정리하는 단계다. 밖에서 부를 수 없고, 로그아웃한 뒤라면 다시 확인할 로그인이 없어 오류만 남는다
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        // 검사 기록·분석·결과지·참고 자료는 로그인한 임상심리사나 관리자만 쓴다.
                        // 공지, 문의, 병원 이름 추천, 로그인·가입·비밀번호 찾기 API는 로그인 전에도 열려 있다
                        .requestMatchers("/api/notices/**", "/api/inquiries/**", "/api/hospitals"
                            , "/api/account/csrf", "/api/account/signup", "/api/account/login", "/api/account/password/reset"
                            , "/api/account/password/reset/confirm"
                            , "/api/account/me", "/api/auth/**").permitAll()
//                        .requestMatchers("/api/exams/**", "/api/record/**", "/api/analysis/**", "/api/reference/**")
                        .anyRequest().hasAnyRole("ADMIN", "USER"))
                .securityContext(s -> s.securityContextRepository(securityContextRepository()))
                .addFilterAfter(new RevokedSessionFilter(sessionRevoker), SecurityContextHolderFilter.class)
                .addFilterBefore(new RememberMeFilter(rememberMe, accounts, sessionLogin, loginGuard), AnonymousAuthenticationFilter.class)
                .headers(h -> h.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) ->
                                writeJson(req, res, HttpStatus.UNAUTHORIZED,
                                        req.getRequestURI().startsWith("/api/admin") ? "관리자 로그인이 필요합니다." : "로그인이 필요합니다."))
                        .accessDeniedHandler((req, res, ex) ->
                                writeJson(req, res, HttpStatus.FORBIDDEN,
                                        "요청이 거부되었습니다. 페이지를 새로 고친 뒤 다시 시도해 주세요.")));
        return http.build();
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        PasswordEncoder bcrypt = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        // bcrypt는 72바이트를 넘으면 예외를 던진다(한글은 한 글자가 3바이트). 저장하는 모든 곳이 여기를 거치므로 여기서 이유를 알린다
        return new PasswordEncoder() {
            @Override
            public String encode(CharSequence raw) {
                if (raw.toString().getBytes(StandardCharsets.UTF_8).length > 72) {
                    throw ApiException.badRequest("비밀번호가 너무 깁니다. 영문·숫자는 72자까지이고, 한글은 한 글자가 3자로 계산됩니다.");
                }
                return bcrypt.encode(raw);
            }

            @Override
            public boolean matches(CharSequence raw, String encoded) {
                return bcrypt.matches(raw, encoded);
            }
        };
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOrigins(Arrays.stream(props.corsOrigins().split(",")).map(String::trim).toList());
        c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        c.setAllowedHeaders(List.of("*"));
        c.setExposedHeaders(List.of("Content-Disposition"));
        // 관리자 세션 쿠키를 주고받는다
        c.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", c);
        return source;
    }
}
