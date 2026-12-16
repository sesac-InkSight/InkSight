package com.inksight.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검사 관련 API는 임상심리사 로그인, 관리자 API는 관리자 로그인이 필요하다.
 *
 * <ul>
 *   <li>로그인 상태는 서버 세션(JSESSIONID 쿠키)으로 유지한다. 토큰을 브라우저 저장소에 두지 않는다.</li>
 *   <li>프런트는 GET /api/auth/csrf로 CSRF 토큰을 받아
 *       X-CSRF-TOKEN 헤더에 담는다.</li>
 *   <li>비밀번호는 bcrypt 해시로 저장한다.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {
    private final AppProperties props;

    public SecurityConfig(AppProperties props) {
        this.props = props;
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static void writeJson(HttpServletRequest req, HttpServletResponse res, HttpStatus status, String message)
            throws IOException {
        res.setStatus(status.value());
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write(JSON.writeValueAsString(new ErrorResponse(status, message, req.getRequestURI())));
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) {
        http
                .cors(Customizer.withDefaults())
                .csrf(c -> c.ignoringRequestMatchers("/api/notices/**", "/api/inquiries/**",
                        "/api/hospitals/**", "/api/reference/**", "/h2-console/**"))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/exams/**", "/api/record/**", "/api/analysis",
                                "/api/ocr/**").hasRole("USER")
                        .anyRequest().permitAll())
                .securityContext(s -> s.securityContextRepository(securityContextRepository()))
                .headers(h -> h.frameOptions(HeadersConfigurer.FrameOptionsConfig::sameOrigin))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) ->
                                writeJson(req, res, HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."))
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
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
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
