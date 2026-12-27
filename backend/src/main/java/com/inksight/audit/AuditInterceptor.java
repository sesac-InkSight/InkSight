package com.inksight.audit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * 내담자 검사 기록을 다루는 요청을 응답이 끝난 뒤 감사 기록에 남긴다(성공과 실패 모두. 실패한 접근 시도도 단서가 된다).
 * 화면이 계속 불러 대는 상태 확인과 검색 추천어는 남기지 않는다. 자동 저장은 같은 검사에 5분에 한 번만 남긴다.
 */
public class AuditInterceptor implements HandlerInterceptor {
    private static final Pattern POLLING = Pattern.compile("/api/ocr/(\\d+|status)|/api/exams/\\d+/analysis/status|/api/exams/suggest");
    private static final Duration AUTOSAVE_GAP = Duration.ofMinutes(5);
    private static final int MAX_PATH = 200;

    private final AuditLog audit;
    private final Map<String, Instant> lastAutosave = new ConcurrentHashMap<>();

    public AuditInterceptor(AuditLog audit) {
        this.audit = audit;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        String method = req.getMethod();
        String path = req.getRequestURI();
        if ("OPTIONS".equals(method) || ("GET".equals(method) && POLLING.matcher(path).matches())) {
            return;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean known = auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
        String actor = known ? auth.getName() : "anonymous";
        Long examId = examIdOf(req);
        if (isAutosave(method, path) && throttled(actor + "|" + examId)) {
            return;
        }
        int status = ex != null && res.getStatus() < 400 ? 500 : res.getStatus();
        audit.record(new AuditLog.Entry(AuditLog.now(), actor,
                known ? auth.getAuthorities().stream().map(a -> a.getAuthority().replaceFirst("^ROLE_", "")).findFirst().orElse("") : "",
                req.getRemoteAddr(), actionOf(method, path), method,
                path.length() > MAX_PATH ? path.substring(0, MAX_PATH) : path, examId, jobIdOf(req), status));
    }

    static String actionOf(String method, String path) {
        if (path.endsWith(".docx") || path.endsWith(".hwpx")) {
            return "DOWNLOAD";
        }
        return switch (method) {
            case "GET", "HEAD" -> "VIEW";
            case "DELETE" -> "DELETE";
            case "POST" -> path.equals("/api/exams") ? "CREATE" : "WRITE";
            default -> "WRITE";
        };
    }

    private static boolean isAutosave(String method, String path) {
        return "POST".equals(method) && path.equals("/api/record");
    }

    private boolean throttled(String key) {
        Instant now = Instant.now();
        if (lastAutosave.size() > 1_000) {
            lastAutosave.values().removeIf(t -> now.isAfter(t.plus(AUTOSAVE_GAP)));
        }
        Instant last = lastAutosave.get(key);
        if (last != null && now.isBefore(last.plus(AUTOSAVE_GAP))) {
            return true;
        }
        lastAutosave.put(key, now);
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> pathVars(HttpServletRequest req) {
        Object v = req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return v instanceof Map<?, ?> m ? (Map<String, String>) m : Map.of();
    }

    private static final String TARGET_EXAM = AuditInterceptor.class.getName() + ".examId";

    /** 검사 번호가 주소나 요청 값이 아니라 본문에 들어 있는 요청에서, 컨트롤러가 어느 검사인지 알려 준다. */
    public static void target(long examId) {
        if (RequestContextHolder.getRequestAttributes() != null) {
            RequestContextHolder.currentRequestAttributes().setAttribute(TARGET_EXAM, examId, RequestAttributes.SCOPE_REQUEST);
        }
    }

    /** /api/exams/{id}/... 의 id, 요청 값 examId, 또는 컨트롤러가 알려 준 값 */
    private static Long examIdOf(HttpServletRequest req) {
        if (req.getAttribute(TARGET_EXAM) instanceof Long id) {
            return id;
        }
        Long id = parse(req.getRequestURI().startsWith("/api/exams/") || req.getRequestURI().startsWith("/api/trash/") ? pathVars(req).get("id") : null);
        return id != null ? id : parse(req.getParameter("examId"));
    }

    private static Long jobIdOf(HttpServletRequest req) {
        return parse(pathVars(req).get("jobId"));
    }

    private static Long parse(String s) {
        try {
            return s == null ? null : Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
