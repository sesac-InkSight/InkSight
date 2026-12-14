package com.inksight.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "inksight")
public record AppProperties(String storagePath, String privateDataPath, String corsOrigins, String cardImagePath, Ai ai) {

    /**
     * @param provider       dummy(가짜 응답) | server(Python AI 서버)
     * @param apiKey         검사지 사진 읽기(OCR)용 키
     * @param ocrProvider    검사지 사진 읽기만 따로 고른다(dummy / claude)
     * @param ocrModel       검사지 사진 읽기에 쓸 모델
     * @param serverUrl      AI 서버 주소. 예: http://localhost:8000
     * @param timeoutSeconds 반응 1개를 AI 서버에 요청할 때의 시간 제한(초)
     * @param concurrency    동시에 요청할 반응 수. AI 회사의 요청 과다(429)가 나오면 줄인다
     * @param lowConfidence  확신도가 이 값보다 낮으면 "확신 낮음". 정답 세트로 정하기 전까지 임시값
     */
    public record Ai(String provider, String apiKey, String ocrProvider, String ocrModel,
                     String serverUrl, Integer timeoutSeconds, Integer concurrency, Double lowConfidence) {

        public int timeout() {
            return timeoutSeconds == null ? 200 : timeoutSeconds;
        }

        public int threads() {
            return concurrency == null || concurrency < 1 ? 10 : concurrency;
        }

        public double lowThreshold() {
            return lowConfidence == null ? 0.7 : lowConfidence;
        }
    }

    public Ai aiOrDefault() {
        return ai == null ? new Ai("dummy", null, null, null, null, null, null, null) : ai;
    }
}
