package com.inksight.ocr;

/** 검사지 사진을 읽는 AI. 구현은 inksight.ai.ocr-provider로 고른다(dummy / server=Python AI 서버). */
public interface OcrAi {

    /** @param rawText AI가 돌려준 글(JSON이어야 한다). 형식 검사는 호출한 쪽이 한다. */
    record Result(String rawText, String model, long inputTokens, long outputTokens) {}

    Result read(byte[] jpeg);

    /** 불러오기: 문서 파일(docx·hwpx·pdf·txt)을 읽는다. 결과 형식은 사진 읽기와 같다. */
    Result readDocument(byte[] file, String ext);
}
