package com.inksight.ocr;

import com.inksight.usage.UsageMeter;

/** 검사지 사진을 읽는 AI. 구현은 inksight.ai.ocr-provider로 고른다(dummy / server=Python AI 서버). */
public interface OcrAi {

    /**
     * @param rawText AI가 돌려준 글(JSON이어야 한다). 형식 검사는 호출한 쪽이 한다.
     * @param usage   쓴 토큰과 추정 금액. 실제 호출이 없으면(더미) null
     */
    record Result(String rawText, String model, long inputTokens, long outputTokens, UsageMeter.Usage usage) {
        public Result(String rawText, String model, long inputTokens, long outputTokens) {
            this(rawText, model, inputTokens, outputTokens, null);
        }
    }

    Result read(byte[] jpeg);

    /** 불러오기: 문서 파일(docx·hwpx·pdf·txt)을 읽는다. 결과 형식은 사진 읽기와 같다. */
    Result readDocument(byte[] file, String ext);
}
