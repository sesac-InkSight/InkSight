package com.inksight.ocr;

import com.fasterxml.jackson.annotation.JsonRawValue;

public class OcrDtos {
    /** result는 AI가 돌려준 JSON 초안이다(검사 기록이 아니다). 끝나지 않았거나 실패하면 null. */
    public record Job(Long id, Long examId, String status, @JsonRawValue String result, String error, String model,
                      Long inputTokens, Long outputTokens) {}
}
