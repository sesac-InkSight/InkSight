package com.inksight.audit;

import com.inksight.exam.ExamDtos.PageResult;
import java.time.LocalDate;
import java.util.Locale;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 감사 기록 화면 API(읽기 전용). /api/admin/** 는 관리자만 부를 수 있다(SecurityConfig). */
@RestController
@RequestMapping("/api/admin/audit")
public class AdminAuditController {
    private final AuditLog audit;

    public AdminAuditController(AuditLog audit) {
        this.audit = audit;
    }

    /** 기간을 비우면 오늘까지 7일. actor는 일부만 적어도 된다 */
    @GetMapping
    public PageResult<AuditLog.Entry> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) Long examId,
            @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.minusDays(6);
        String who = actor == null ? "" : actor.trim().toLowerCase(Locale.ROOT);
        int pageNo = Math.max(page, 0);
        int pageSize = Math.clamp(size, 1, 100);
        AuditLog.Found found = audit.find(start, end, e -> (who.isEmpty() || e.actor().toLowerCase(Locale.ROOT).contains(who))
                && (examId == null || examId.equals(e.examId()))
                && (action == null || action.isBlank() || action.equals(e.action())), pageNo, pageSize);
        return new PageResult<>(found.items(), pageNo, pageSize, found.total(), (int) ((found.total() + pageSize - 1) / pageSize));
    }
}
