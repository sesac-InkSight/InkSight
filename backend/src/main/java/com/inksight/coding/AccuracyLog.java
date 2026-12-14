package com.inksight.coding;

import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDocument;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 정확도 기록(부호 추천 Agent 4-2, 테이블 정의서 AI_FEEDBACK). 반응을 확정할 때마다 ai_feedback 표에 한 줄 남긴다.
 * 원문 대신 AI 서버가 가린 원문을 남긴다. 기록에 실패해도 확정은 막지 않는다.
 */
@Component
public class AccuracyLog {
    private static final Logger log = LoggerFactory.getLogger(AccuracyLog.class);
    private static final List<String> ROMAN = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");
    private final AiFeedbackRepository repo;
    private final AdminUserRepository users;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public AccuracyLog(AiFeedbackRepository repo, AdminUserRepository users) {
        this.repo = repo;
        this.users = users;
    }

    public void record(ExamDocument doc, ExamDocument.Response r) {
        ExamDocument.Coding c = r.getCoding();
        try {
            AiFeedback f = new AiFeedback();
            f.setExamId(doc.getId());
            f.setCodingId(parseLong(r.getId()));
            f.setUserId(currentUserId());
            f.setCardNo(ROMAN.indexOf(r.getCard()) + 1);
            f.setResponseNo(r.getNo());
            f.setCode(c.getCode());
            f.setAiCode(c.getAiCode());
            List<String> issues = c.getRuleIssues() == null ? List.of() : c.getRuleIssues();
            f.setRuleIssues(issues.size());
            f.setRuleIssueList(mapper.writeValueAsString(issues));
            f.setAiModel(c.getAiModel());
            f.setPromptVersion(parseInt(c.getPromptVersion()));
            f.setConfidence(c.getConfidence());
            f.setModified(c.getAiCode() == null || !Objects.equals(c.getAiCode(), c.getCode()));
            f.setResponseMasked(c.getResponseMasked());
            f.setReasonMasked(c.getReasonMasked());
            repo.save(f);
        } catch (RuntimeException e) {
            log.warn("정확도 기록을 남기지 못했습니다 (검사 {}, 반응 {}): {}", doc.getId(), r.getNo(), e.getMessage());
        }
    }

    private Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) {
            return null;
        }
        return users.findByLoginId(auth.getName()).map(u -> u.getId()).orElse(null);
    }

    private static Long parseLong(String s) {
        try {
            return s == null ? null : Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** "1" → 1. 더미("dummy-v1")처럼 숫자가 아니면 비운다 */
    private static Integer parseInt(String s) {
        try {
            return s == null ? null : Integer.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
