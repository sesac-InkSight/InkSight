package com.inksight.ocr;

import com.inksight.common.ApiException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 개발·시험 기간에 AI 토큰이 한꺼번에 나가지 않게, 계정당 사진 읽기 횟수를 제한한다.
 * [이미지 분석]을 한 번 누른 것이 1회다. 화면은 그때 올리는 사진에 같은 번호(batch)를 붙이고, 한 번호로는
 * 사진을 {@link OcrService#MAX_OPEN_PHOTOS}장까지만 받는다. 올린 사진을 지워도 돌려주지 않는다(AI는 이미 불렀다). 0이면 제한이 없다.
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
    // 계정 → (번호 → 그 번호로 받은 사진 수). 값은 compute 안에서 새로 만들어 바꿔 끼운다
    private final Map<String, Map<String, Integer>> used = new ConcurrentHashMap<>();

    public OcrQuota(@Value("${inksight.ocr-limit-per-account:5}") int limit) {
        this.limit = Math.max(0, limit);
    }

    public int limit() {
        return limit;
    }

    public int used(String key) {
        return used.getOrDefault(key, Map.of()).size();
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

    /**
     * 사진 한 장을 받기 전에 부른다. 처음 보는 번호면 1회를 쓰고, 한도를 넘으면 429로 거절한다.
     * 돌려주는 것은 이 사진을 AI에 보내지 못했을 때 부를 취소 동작이다. 그 번호의 사진이 모두 취소되면 1회를 돌려준다.
     */
    public Runnable use(String key, String batch) {
        if (limit == 0) {
            return () -> {};
        }
        // 번호가 없거나 너무 길면 한 장을 1회로 센다
        String id = batch == null || batch.isBlank() || batch.length() > 64 ? UUID.randomUUID().toString() : batch;
        used.compute(key, (k, batches) -> {
            Map<String, Integer> next = batches == null ? new HashMap<>() : new HashMap<>(batches);
            if (!next.containsKey(id) && next.size() >= limit) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, LIMIT_REACHED, "개발·시험 중이라 계정당 사진 읽기는 "
                        + limit + "회까지 쓸 수 있습니다. 한도를 모두 썼습니다.");
            }
            if (next.merge(id, 1, Integer::sum) > OcrService.MAX_OPEN_PHOTOS) {
                throw ApiException.conflict("한 번에 올릴 수 있는 사진은 최대 " + OcrService.MAX_OPEN_PHOTOS + "장입니다.");
            }
            return next;
        });
        return () -> used.computeIfPresent(key, (k, batches) -> {
            Map<String, Integer> next = new HashMap<>(batches);
            next.computeIfPresent(id, (b, photos) -> photos > 1 ? photos - 1 : null);
            return next;
        });
    }
}
