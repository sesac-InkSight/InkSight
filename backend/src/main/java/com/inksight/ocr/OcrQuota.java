package com.inksight.ocr;

import com.inksight.common.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 개발·시험 기간에 AI 토큰이 한꺼번에 나가지 않게, 계정당 사진 읽기 횟수를 제한한다.
 * [이미지 분석]을 한 번 누른 것이 1회다. 화면은 그때 올리는 사진에 같은 번호(batch)를 붙이고, 한 번호로는
 * 사진을 {@link OcrService#MAX_OPEN_PHOTOS}장까지만 받는다. 올린 사진을 지워도 돌려주지 않는다(AI는 이미 불렀다). 0이면 제한이 없다.
 * 횟수는 DB(ocr_usage)에 둬서 서버를 다시 켜도 남는다. 다시 쓰게 하려면 그 계정의 행을 지운다.
 * shortcut: 세고 넣는 것을 서버 한 대 안에서만 차례대로 한다(synchronized). 여러 대로 늘리면 DB 잠금이 필요하다.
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
    private final JdbcTemplate jdbc;

    public OcrQuota(@Value("${inksight.ocr-limit-per-account:5}") int limit, JdbcTemplate jdbc) {
        this.limit = Math.max(0, limit);
        this.jdbc = jdbc;
    }

    public int limit() {
        return limit;
    }

    public int used(String key) {
        return jdbc.queryForObject("select count(*) from ocr_usage where account = ?", Integer.class, key);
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
    public synchronized Runnable use(String key, String batch) {
        if (limit == 0) {
            return () -> {};
        }
        // 번호가 없거나 너무 길면 한 장을 1회로 센다
        String id = batch == null || batch.isBlank() || batch.length() > 64 ? UUID.randomUUID().toString() : batch;
        List<Integer> photos = jdbc.queryForList("select photos from ocr_usage where account = ? and batch = ?", Integer.class, key, id);
        if (photos.isEmpty()) {
            if (used(key) >= limit) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, LIMIT_REACHED, "개발·시험 중이라 계정당 사진 읽기는 "
                        + limit + "회까지 쓸 수 있습니다. 한도를 모두 썼습니다.");
            }
            jdbc.update("insert into ocr_usage (account, batch, photos) values (?, ?, 1)", key, id);
        } else if (photos.getFirst() >= OcrService.MAX_OPEN_PHOTOS) {
            throw ApiException.conflict("한 번에 올릴 수 있는 사진은 최대 " + OcrService.MAX_OPEN_PHOTOS + "장입니다.");
        } else {
            jdbc.update("update ocr_usage set photos = photos + 1 where account = ? and batch = ?", key, id);
        }
        return () -> refund(key, id);
    }

    private synchronized void refund(String key, String batch) {
        jdbc.update("update ocr_usage set photos = photos - 1 where account = ? and batch = ?", key, batch);
        jdbc.update("delete from ocr_usage where account = ? and batch = ? and photos <= 0", key, batch);
    }

    /** 탈퇴할 때 부른다. */
    public void forget(String key) {
        jdbc.update("delete from ocr_usage where account = ?", key);
    }
}
