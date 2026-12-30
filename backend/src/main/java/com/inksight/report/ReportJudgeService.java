package com.inksight.report;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamReportJudge;
import com.inksight.exam.ExamReportJudgeStorage;
import com.inksight.exam.ExamService;
import com.inksight.usage.AiUsage;
import com.inksight.usage.AiUsageService;
import com.inksight.usage.UsageMeter;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * AI 원본 보고서 평가 및 평가 이력 조회 (#97).
 * 보고서 본문과 검사 상태를 변경하지 않는다. 사용자가 요청할 때만 평가한다.
 */
@Service
public class ReportJudgeService {
    private static final Logger log = LoggerFactory.getLogger(ReportJudgeService.class);
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    public static final String ALREADY_RUNNING = "JUDGE_ALREADY_RUNNING";
    /** 평가는 끝났지만 이력을 DB에 남기지 못했다 */
    public static final String SAVE_FAILED = "JUDGE_SAVE_FAILED";

    private final ExamService exams;
    private final ExamReportJudgeStorage storage;
    private final ServerReportJudge judge;
    private final AiUsageService usage;

    /** 평가 중인 검사. 보고서 생성(ReportService)과 같이 서버가 한 대일 때만 중복을 막는다 */
    private final Set<Long> evaluatingExamIds = ConcurrentHashMap.newKeySet();

    public ReportJudgeService(ExamService exams, ExamReportJudgeStorage storage, ServerReportJudge judge,
                              AiUsageService usage) {
        this.exams = exams;
        this.storage = storage;
        this.judge = judge;
        this.usage = usage;
    }

    /** 이력에 남긴 평가 한 번. 평가가 실패해도 이력은 남으므로 succeeded로 가린다 */
    public record RunResult(Long judgeId, boolean succeeded, String errorCode, String errorMessage) {}

    /** 임상 점수와 문장 품질 점수는 따로 둔다. 둘을 합친 점수는 만들지 않는다 */
    public record HistoryItem(
            Long judgeId,
            String status,
            String contentHash,
            String reportPromptVersion,
            BigDecimal clinicalScore,
            BigDecimal writingScore,
            Boolean additionalReviewRequired,
            Integer criticalIssueCount,
            JsonNode result,
            String errorCode,
            String errorMessage,
            String judgeModel,
            String judgePromptVersion,
            String judgePromptFingerprint,
            Long inputTokens,
            Long outputTokens,
            BigDecimal estimatedCostUsd,
            BigDecimal elapsedSeconds,
            LocalDateTime createdAt) {

        static HistoryItem from(ExamReportJudge row) {
            return new HistoryItem(row.getId(), row.getStatus().name(), row.getContentHash(),
                    row.getReportPromptVersion(), row.getClinicalScore(), row.getWritingScore(),
                    row.getAdditionalReviewRequired(), row.getCriticalIssueCount(),
                    row.getResult() == null ? null : JSON.readTree(row.getResult()),
                    row.getErrorCode(), row.getErrorMessage(), row.getJudgeModel(), row.getJudgePromptVersion(),
                    row.getJudgePromptFingerprint(), row.getInputTokens(), row.getOutputTokens(),
                    row.getEstimatedCostUsd(), row.getElapsedSeconds(), row.getCreatedAt());
        }
    }

    public RunResult evaluate(long examId) {
        exams.requireOwned(examId);
        if (!evaluatingExamIds.add(examId)) {
            throw new ApiException(HttpStatus.CONFLICT, ALREADY_RUNNING,
                    "이미 보고서를 평가하고 있습니다. 잠시 후 다시 시도해 주세요.");
        }
        try {
            ExamReportJudgeStorage.Snapshot input = storage.snapshot(examId);
            UsageMeter meter = UsageMeter.single();
            // 여기서는 트랜잭션도 행 잠금도 없다. 몇 분이 걸려도 다른 저장을 막지 않는다
            ServerReportJudge.Evaluation e = judge.evaluate(
                    examId, input.summary(), input.content(), input.basis(), input.promptVersion());
            record(examId, e, meter);
            Long judgeId;
            try {
                judgeId = e.succeeded()
                        ? storage.saveSuccess(input, e.result())
                        : storage.saveFailure(input, e.errorCode(), e.errorMessage(), e.metadata());
            } catch (ApiException discarded) {
                // 버린 평가에 쓴 비용을 셀 수 있게 사용량만 남긴다. 점수와 내용은 남기지 않는다
                log.warn("보고서 평가 결과를 저장하지 않음: examId={}, status={}, code={}, {}",
                        examId, discarded.getStatus().value(), discarded.getCode(),
                        ExamReportJudgeStorage.usageForLog(e.metadata()));
                throw discarded;
            } catch (RuntimeException failed) {
                // DB 오류 문구에는 저장하려던 값이 섞일 수 있어 종류만 남긴다
                log.error("보고서 평가 이력 저장 실패: examId={}, error={}, {}", examId,
                        failed.getClass().getSimpleName(), ExamReportJudgeStorage.usageForLog(e.metadata()));
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, SAVE_FAILED,
                        "평가 결과를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
            return new RunResult(judgeId, e.succeeded(), e.errorCode(), e.errorMessage());
        } finally {
            evaluatingExamIds.remove(examId);
        }
    }

    /** 관리자 [AI 사용량]에 남긴다. 평가 이력은 검사를 지우면 함께 지워지지만 이 기록은 남는다 */
    private void record(long examId, ServerReportJudge.Evaluation e, UsageMeter meter) {
        JsonNode m = e.metadata() == null ? MissingNode.getInstance() : e.metadata();
        JsonNode u = m.path("usage");
        String model = m.path("judge_model").asString(null);
        UsageMeter.Usage used = u.path("input_tokens").isNumber()
                ? new UsageMeter.Usage(model, u.path("input_tokens").asLong(), u.path("cached_tokens").asLong(0),
                        u.path("output_tokens").asLong(0),
                        u.path("estimated_cost_usd").isNumber() ? u.path("estimated_cost_usd").decimalValue() : null)
                : null;
        if (e.succeeded()) {
            meter.answered(model, m.path("judge_prompt_version").asString(null), used);
        } else {
            meter.add(used);
        }
        usage.record(AiUsage.JUDGE, examId, meter, e.succeeded() ? null : AiUsageService.failure(e.errorCode()));
    }

    public List<HistoryItem> history(long examId) {
        return storage.findHistory(examId).stream().map(HistoryItem::from).toList();
    }
}
