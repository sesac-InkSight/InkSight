package com.inksight.usage;

import java.math.BigDecimal;

/** AI 요청 한 번(부호화는 검사 한 건 분석)에 쓴 토큰을 더한다. 반응 여러 개를 동시에 요청하므로 잠그고 더한다. */
public class UsageMeter {
    /** AI 서버가 알려 준 반응 하나의 사용량. costUsd가 null이면 단가를 모르는 모델이다 */
    public record Usage(String model, long inputTokens, long cachedTokens, long outputTokens, BigDecimal costUsd) {}

    private final long startedAt = System.currentTimeMillis();
    private int total;
    private int answered;
    private String model;
    private String promptVersion;
    private long input;
    private long cached;
    private long output;
    private BigDecimal cost;
    private boolean unpriced;

    public synchronized void start(int total) {
        this.total = total;
    }

    /** 반응을 나누지 않는 요청(보고서, 평가, 사진 읽기) */
    public static UsageMeter single() {
        UsageMeter m = new UsageMeter();
        m.start(1);
        return m;
    }

    /** AI가 답한 반응 하나 */
    public synchronized void answered(String model, String promptVersion, Usage usage) {
        answered++;
        this.model = model;
        this.promptVersion = promptVersion;
        add(usage);
    }

    /** 실패한 요청이 이미 쓴 토큰도 더한다. AI 서버가 알려 주지 않았으면 null */
    public synchronized void add(Usage u) {
        if (u == null) {
            return;
        }
        if (model == null) {
            model = u.model();
        }
        input += u.inputTokens();
        cached += u.cachedTokens();
        output += u.outputTokens();
        if (u.costUsd() == null) {
            unpriced = true;
        } else {
            cost = cost == null ? u.costUsd() : cost.add(u.costUsd());
        }
    }

    /** errorCode가 null이면 끝까지 돈 분석이다. 그중 일부 반응만 실패했으면 PARTIAL */
    synchronized AiUsage toRow(String feature, long examId, String errorCode) {
        AiUsage row = new AiUsage();
        int failed = errorCode != null && total == 1 ? 1 : total - answered; // 답은 왔지만 쓸 수 없던 요청도 실패다
        row.setFeature(feature);
        row.setExamId(examId);
        row.setTotalCount(total);
        row.setFailedCount(failed);
        row.setStatus(errorCode != null || (total > 0 && failed == total) ? AiUsage.FAILED
                : failed > 0 ? AiUsage.PARTIAL : AiUsage.SUCCEEDED);
        row.setErrorCode(errorCode == null && failed > 0 ? "NO_SUGGESTION" : errorCode);
        row.setAiModel(model);
        row.setPromptVersion(promptVersion);
        row.setInputTokens(input);
        row.setCachedTokens(cached);
        row.setOutputTokens(output);
        row.setCostUsd(unpriced ? null : cost);
        row.setElapsedMs(System.currentTimeMillis() - startedAt);
        return row;
    }

    synchronized boolean started() {
        return total > 0;
    }
}
