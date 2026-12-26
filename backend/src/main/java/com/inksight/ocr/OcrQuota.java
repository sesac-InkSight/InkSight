package com.inksight.ocr;

import com.inksight.common.ApiException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 개발·시험 기간에 AI 토큰이 한꺼번에 나가지 않게, 계정당 사진 읽기(업로드) 횟수를 제한한다.
 * 한 장을 올릴 때마다 1회이고, 올린 사진을 지워도 돌려주지 않는다(AI는 이미 불렀다). 0이면 제한이 없다.
 * shortcut: 횟수를 서버 메모리에 두므로 서버를 다시 켜면 0으로 돌아간다. 운영에서 제한이 필요하면 DB로 옮긴다.
 */
@Component
public class OcrQuota {
    /** AI를 부르기 전에 실패했다(AI 서버에 연결 실패, 인증 거절). 쓴 횟수를 돌려준다 */
    public static final String AI_NOT_CALLED = "AI_NOT_CALLED";
    public static final String LIMIT_REACHED = "OCR_LIMIT_REACHED";
    /** AI 회사의 사용 한도·잔액이 바닥났다(AI 서버가 503). 모든 계정이 쓸 수 없다 */
    public static final String PROVIDER_EXHAUSTED = "AI_QUOTA_EXHAUSTED";
    /** 바닥났다고 안 뒤 이만큼은 AI를 부르지 않는다. 지나면 한 번 시험 삼아 불러 보고, 또 바닥이면 다시 막는다 */
    static final java.time.Duration EXHAUSTED_COOLDOWN = java.time.Duration.ofMinutes(10);

    // shortcut: 서버 메모리에만 둔다. 다시 켜면 풀리고, 충전한 걸 바로 알 방법도 없다(쿨다운 뒤 시험 호출로 안다)
    private volatile java.time.Instant exhaustedAt;

    private final int limit;
    private final Map<String, Integer> used = new ConcurrentHashMap<>();

    public OcrQuota(@Value("${inksight.ocr-limit-per-account:10}") int limit) {
        this.limit = Math.max(0, limit);
    }

    public int limit() {
        return limit;
    }

    public int used(String key) {
        return used.getOrDefault(key, 0);
    }

    public void markExhausted() {
        exhaustedAt = java.time.Instant.now();
    }

    public void clearExhausted() {
        exhaustedAt = null;
    }

    /** 쿨다운 안이면 true */
    public boolean exhausted() {
        java.time.Instant t = exhaustedAt;
        return t != null && java.time.Instant.now().isBefore(t.plus(EXHAUSTED_COOLDOWN));
    }

    public static final String EXHAUSTED_MESSAGE =
            "AI 사용량(토큰)을 모두 써서 지금은 사진을 읽을 수 없습니다. 검사 기록은 직접 입력해 주세요. 관리자가 AI 사용 한도를 늘린 뒤 다시 시도할 수 있습니다.";

    /** 1회를 쓴다. 한도를 넘으면 429로 거절한다. */
    public void use(String key) {
        if (limit == 0) {
            return;
        }
        used.compute(key, (k, n) -> {
            int now = n == null ? 0 : n;
            if (now >= limit) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, LIMIT_REACHED, "개발·시험 중이라 계정당 사진 읽기는 "
                        + limit + "회까지 쓸 수 있습니다. 한도를 모두 썼습니다.");
            }
            return now + 1;
        });
    }

    /** 사진을 받기 전에 실패해 AI를 부르지 않았으면 쓴 횟수를 돌려준다. */
    public void refund(String key) {
        if (limit > 0) {
            used.computeIfPresent(key, (k, n) -> n > 1 ? n - 1 : null);
        }
    }
}
