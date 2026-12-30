package com.inksight.report;

import java.util.Map;

/**
 * AI 보고서 초안. 구조적 요약 수치만 근거로 가설 형태의 문단을 쓴다.
 * 진단명과 단정 표현은 쓰지 않는다.
 */
public interface ReportAi {

    Draft draft(long examId, Map<String, Object> summary);

    String modelName();

    /** @param basis 초안이 근거로 쓴 점수 */
    record Draft(
            String text,
            Map<String, String> basis,
            String model,
            String promptVersion
    ) {}
}
