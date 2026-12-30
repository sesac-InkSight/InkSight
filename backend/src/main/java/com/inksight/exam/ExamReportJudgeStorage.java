package com.inksight.exam;

import com.inksight.common.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * AI 보고서 평가의 입력 읽기와 이력 저장 (#97).
 * 읽기와 저장은 각각 짧은 트랜잭션이고, 그 사이의 LLM 호출 동안에는 트랜잭션도 행 잠금도 없다.
 */
@Service
public class ExamReportJudgeStorage {

    public static final String REPORT_VERSION = "v16";
    /** 평가할 수 없는 상태 */
    public static final String NOT_AVAILABLE = "JUDGE_NOT_AVAILABLE";
    /** 평가하는 동안 입력이 바뀌어 결과를 버렸다 */
    public static final String INPUT_CHANGED = "JUDGE_INPUT_CHANGED";

    private final ExamService exams;
    private final ExamFileRepository files;
    private final ExamReportRepository reports;
    private final ExamReportJudgeRepository judges;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public ExamReportJudgeStorage(ExamService exams, ExamFileRepository files, ExamReportRepository reports,
                                  ExamReportJudgeRepository judges) {
        this.exams = exams;
        this.files = files;
        this.reports = reports;
        this.judges = judges;
    }

    /** 평가에 쓰는 값 전부. 저장할 때 다시 읽어 하나라도 다르면 결과를 버린다 */
    public record Snapshot(
            long examId,
            Long reportId,
            Map<String, Object> summary,
            String content,
            Map<String, String> basis,
            String promptVersion) {

        /** 자동으로 만들어지는 toString에는 내담자 기록이 들어간다 */
        @Override
        public String toString() {
            return "Snapshot[examId=" + examId + ", reportId=" + reportId + "]";
        }
    }

    /**
     * 로그인한 계정의 검사에서 평가 입력을 읽는다. 대상은 AI 원본 초안(ai_draft)이고, 요약표는 보고서를 만들 때 확정한 것이다.
     * 검사 행을 잠그고 읽어 DB의 보고서와 파일의 요약표가 서로 다른 시점의 것이 되지 않게 한다.
     */
    @Transactional
    public Snapshot snapshot(long examId) {
        files.findForUpdate(examId).orElseThrow(() -> ApiException.notFound("검사를 찾을 수 없습니다."));
        exams.requireOwned(examId);
        ExamDocument doc = exams.get(examId);
        if (doc.getState() != ExamState.REPORT && doc.getState() != ExamState.COMPLETE) {
            throw unavailable("보고서를 만든 뒤에 평가할 수 있습니다.");
        }
        ExamReport report = reports.findByExamId(examId)
                .orElseThrow(() -> unavailable("평가할 보고서가 없습니다."));
        if (doc.getSummary() == null || !doc.getSummary().isConfirmed()) {
            throw unavailable("확정된 구조적 요약이 없습니다.");
        }
        if (!REPORT_VERSION.equals(report.getPromptVersion())) {
            throw unavailable("보고서 " + REPORT_VERSION + "만 평가할 수 있습니다.");
        }
        Map<String, String> basis = doc.getReport().getBasis();
        if (report.getAiDraft() == null || report.getAiDraft().isBlank() || basis == null || basis.isEmpty()) {
            throw unavailable("AI 원본 초안이나 근거 지표가 없습니다.");
        }
        return new Snapshot(examId, report.getId(), new LinkedHashMap<>(doc.getSummary().sections()),
                report.getAiDraft(), basis, report.getPromptVersion());
    }

    @Transactional
    public Long saveSuccess(Snapshot snapshot, JsonNode result) {
        ExamReportJudge row = newRow(snapshot);
        row.setStatus(ExamReportJudge.Status.SUCCEEDED);
        row.setResult(mapper.writeValueAsString(result));

        JsonNode scores = result.path("score_summary");
        JsonNode review = result.path("review_status");
        row.setClinicalScore(decimal(scores.path("clinical").path("normalized_score"), 2));
        row.setWritingScore(decimal(scores.path("writing_quality").path("normalized_score"), 2));
        row.setAdditionalReviewRequired(review.path("additional_review_required").asBoolean());
        row.setCriticalIssueCount(review.path("critical_issue_count").asInt());
        applyMetadata(row, result.path("metadata"));
        return judges.saveAndFlush(row).getId();
    }

    @Transactional
    public Long saveFailure(Snapshot snapshot, String errorCode, String errorMessage, JsonNode metadata) {
        ExamReportJudge row = newRow(snapshot);
        row.setStatus(ExamReportJudge.Status.FAILED);
        row.setErrorCode(errorCode);
        row.setErrorMessage(errorMessage);
        if (metadata != null) {
            applyMetadata(row, metadata);
            row.setResult(mapper.writeValueAsString(Map.of("metadata", metadata)));
        }
        return judges.saveAndFlush(row).getId();
    }

    /** 최근 평가부터 */
    @Transactional(readOnly = true)
    public List<ExamReportJudge> findHistory(long examId) {
        exams.requireOwned(examId);
        return reports.findByExamId(examId)
                .map(report -> judges.findByReportIdOrderByCreatedAtDescIdDesc(report.getId()))
                .orElseGet(List::of);
    }

    /** 검사 행을 다시 잠그고 입력이 그대로인지 확인한다. 저장이 끝날 때까지 보고서를 지우거나 다시 만들 수 없다 */
    private ExamReportJudge newRow(Snapshot snapshot) {
        Snapshot now;
        try {
            now = snapshot(snapshot.examId());
        } catch (ApiException e) {
            throw NOT_AVAILABLE.equals(e.getCode()) ? changed() : e;
        }
        if (!now.equals(snapshot)) {
            throw changed();
        }
        ExamReportJudge row = new ExamReportJudge();
        row.setReport(reports.getReferenceById(snapshot.reportId()));
        row.setEvaluatedContent(snapshot.content());
        row.setContentHash(hash(snapshot.content()));
        row.setReportPromptVersion(snapshot.promptVersion());
        return row;
    }

    private static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.CONFLICT, NOT_AVAILABLE, message);
    }

    private static ApiException changed() {
        return new ApiException(HttpStatus.CONFLICT, INPUT_CHANGED,
                "평가하는 동안 보고서나 검사가 바뀌어 평가 결과를 저장하지 않았습니다.");
    }

    /** AI 서버가 알려 준 값만 옮긴다. 없거나 칸에 맞지 않는 값은 추정하지 않고 비운다 */
    private static void applyMetadata(ExamReportJudge row, JsonNode metadata) {
        row.setJudgeModel(text(metadata.path("judge_model"), 60));
        row.setJudgePromptVersion(text(metadata.path("judge_prompt_version"), 45));
        row.setJudgePromptFingerprint(text(metadata.path("judge_prompt_fingerprint"), 12));
        JsonNode usage = metadata.path("usage");
        row.setInputTokens(count(usage.path("input_tokens")));
        row.setOutputTokens(count(usage.path("output_tokens")));
        row.setEstimatedCostUsd(decimal(usage.path("estimated_cost_usd"), 6));
        row.setElapsedSeconds(decimal(metadata.path("elapsed_seconds"), 3));
    }

    /** 저장하지 못한 평가의 비용 기록용. 숫자와 모델 이름만 담고, 모르는 값은 null로 적는다 */
    public static String usageForLog(JsonNode metadata) {
        JsonNode m = metadata == null ? MissingNode.getInstance() : metadata;
        JsonNode usage = m.path("usage");
        String model = text(m.path("judge_model"), 60);
        return "model=" + (model != null && model.matches("[A-Za-z0-9._:-]+") ? model : null)
                + ", inputTokens=" + count(usage.path("input_tokens"))
                + ", outputTokens=" + count(usage.path("output_tokens"))
                + ", estimatedCostUsd=" + decimal(usage.path("estimated_cost_usd"), 6);
    }

    private static String text(JsonNode node, int max) {
        return node.isString() && node.asString().length() <= max ? node.asString() : null;
    }

    private static Long count(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.asLong() >= 0 ? node.asLong() : null;
    }

    private static BigDecimal decimal(JsonNode node, int scale) {
        if (!node.isNumber() || !Double.isFinite(node.asDouble()) || Math.abs(node.asDouble()) >= 1_000) {
            return null;
        }
        return node.decimalValue().setScale(scale, RoundingMode.HALF_UP);
    }

    private static String hash(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
