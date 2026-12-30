package com.inksight.common;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "inksight")
public record AppProperties(String storagePath, String privateDataPath, String corsOrigins, String cardImagePath, Ai ai) {

    /**
     * @param provider       dummy(가짜 응답) | server(Python AI 서버)
     * @param serverUrl      AI 서버 주소. 예: http://localhost:8000
     * @param timeoutSeconds 반응 1개를 AI 서버에 요청할 때의 시간 제한(초)
     * @param concurrency    동시에 요청할 반응 수. AI 회사의 요청 과다(429)가 나오면 줄인다
     * @param lowConfidence  확신도가 이 값보다 낮으면 "확신 낮음". 0.5는 v7 정답 세트(130문항)에서 이 아래 반응의
     *                       89%가 2칸 이상 틀린 값(0.7이면 반응의 72%가 확신 낮음이 되어 표시 의미가 없었다, 12-21)
     * @param serverToken    AI 서버에 보내는 공유 비밀(X-Internal-Token 헤더). AI 서버의 AI_SERVER_TOKEN과 같아야 한다. 비우면 헤더를 보내지 않는다
     */
    public record Ai(String provider, String serverUrl, Integer timeoutSeconds, Integer concurrency,
                     Double lowConfidence, String serverToken) {

        /** 토큰에 줄바꿈 등이 섞이면 HTTP 클라이언트가 오류 문장에 토큰 값을 그대로 넣어 로그에 남는다. 여기서 먼저 거른다 */
        public Ai {
            serverToken = serverToken == null ? null : serverToken.strip();
            if (serverToken != null && !serverToken.matches("[!-~]*")) {
                throw new IllegalStateException("AI_SERVER_TOKEN에 쓸 수 없는 글자가 있습니다. 영문, 숫자, 기호만 넣으세요.");
            }
        }

        public int timeout() {
            return timeoutSeconds == null ? 200 : timeoutSeconds;
        }

        public int threads() {
            return concurrency == null || concurrency < 1 ? 10 : concurrency;
        }

        public double lowThreshold() {
            return lowConfidence == null ? 0.5 : lowConfidence;
        }
    }

    public Ai aiOrDefault() {
        return ai == null ? new Ai("dummy", null, null, null, null, null) : ai;
    }
}
