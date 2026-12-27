package com.inksight.coding;

import com.inksight.exam.ExamDtos.PageResult;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 관리자 AI 정확도 화면 API. /api/admin/** 는 관리자만 부를 수 있다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/ai")
public class AdminAiController {
    private final AiAccuracyService service;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public AdminAiController(AiAccuracyService service) {
        this.service = service;
    }

    /** 수락률, 항목별·카드별 수정률, 확신도별 수락률, 모델·프롬프트 버전별 비교, 자주 고친 방향 */
    @GetMapping("/accuracy")
    public AiAccuracyService.Stats accuracy(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) Integer promptVersion) {
        return service.stats(from, to, model, promptVersion);
    }

    /** 고친 반응 하나하나: AI 부호, 확정 부호, 바뀐 항목. 가린 원문은 담지 않는다 */
    @GetMapping("/changes")
    public PageResult<AiAccuracyService.Change> changes(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) Integer promptVersion,
            @RequestParam(required = false) String field,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.changes(from, to, model, promptVersion, field, page, size);
    }

    /**
     * 기록 내려받기(JSON Lines). ai-server/eval/feedback_report.py가 읽는 형식(snake_case).
     * 반응마다 마지막 줄만 담는다. 가린 원문이 들어 있으니 비공개로 다룬다.
     */
    @GetMapping("/feedback/export")
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String model,
            @RequestParam(required = false) Integer promptVersion) {
        StringBuilder sb = new StringBuilder();
        for (AiFeedback f : service.latest(from, to, model, promptVersion)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("feedback_id", f.getId());
            row.put("exam_id", f.getExamId());
            row.put("coding_id", f.getCodingId());
            row.put("user_id", f.getUserId());
            row.put("card_no", f.getCardNo());
            row.put("response_no", f.getResponseNo());
            row.put("code", f.getCode());
            row.put("ai_code", f.getAiCode());
            row.put("rule_issues", f.getRuleIssues());
            row.put("rule_issue_list", readList(f.getRuleIssueList()));
            row.put("ai_model", f.getAiModel());
            row.put("prompt_version", f.getPromptVersion());
            row.put("confidence", f.getConfidence());
            row.put("is_modified", f.isModified());
            row.put("response_masked", f.getResponseMasked());
            row.put("reason_masked", f.getReasonMasked());
            row.put("created_at", f.getCreatedAt() == null ? null : f.getCreatedAt().toString());
            sb.append(mapper.writeValueAsString(row)).append('\n');
        }
        String name = "ai-feedback-" + LocalDate.now() + ".jsonl";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(new MediaType("application", "x-ndjson", StandardCharsets.UTF_8))
                .body(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private List<?> readList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(json, List.class);
        } catch (RuntimeException e) {
            return List.of(json);
        }
    }
}
