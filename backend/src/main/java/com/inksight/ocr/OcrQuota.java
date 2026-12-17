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
    public static final String LIMIT_REACHED = "OCR_LIMIT_REACHED";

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
