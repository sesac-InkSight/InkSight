package com.inksight.coding;

import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 결과지 분석 1건의 진행 상황. 끝난 반응 수와 반응 하나에 걸린 시간으로 전체 예상 시간을 짐작한다.
 * 반응은 concurrency개씩 동시에 AI에 보내므로, 전체 시간은 대략 (묶음 수 × 반응 하나에 걸리는 시간)이다.
 */
final class AnalysisProgress {
    private final int total;
    private final int concurrency;
    private final long startedAt;
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicLong spentMs = new AtomicLong(); // 끝난 반응들이 걸린 시간의 합

    AnalysisProgress(int total, int concurrency, long startedAt) {
        this.total = total;
        this.concurrency = Math.max(1, concurrency);
        this.startedAt = startedAt;
    }

    /** 반응 하나가 끝났다. ms는 그 반응에 걸린 시간 */
    void finished(long ms) {
        spentMs.addAndGet(Math.max(0, ms));
        done.incrementAndGet();
    }

    int total() {
        return total;
    }

    int done() {
        return done.get();
    }

    long elapsedMs(long now) {
        return Math.max(0, now - startedAt);
    }

    /** 끝난 반응들의 평균 시간. 아직 끝난 반응이 없으면 -1 */
    long averageMs() {
        int d = done.get();
        return d == 0 ? -1 : spentMs.get() / d;
    }

    /** 전체 예상 시간. 끝난 반응이 없으면 fallbackMs(최근 분석의 반응당 평균)를 쓴다 */
    long expectedMs(long fallbackMs) {
        long per = averageMs() < 0 ? fallbackMs : averageMs();
        int rounds = (total + concurrency - 1) / concurrency;
        return rounds * per;
    }

    /**
     * 새 분석이 시작되기까지 기다릴 시간. 동시에 slots건까지 돌고, 자리가 나는 대로 앞에서부터 들어간다고 본다.
     * runningMs는 지금 도는 분석들의 남은 시간, aheadMs는 앞에서 기다리는 분석들의 예상 시간(차례 순서)
     */
    static long waitMs(int slots, List<Long> runningMs, List<Long> aheadMs) {
        PriorityQueue<Long> freeAt = new PriorityQueue<>(runningMs); // 자리마다 비는 시각
        while (freeAt.size() < slots) {
            freeAt.add(0L);
        }
        for (long ms : aheadMs) {
            freeAt.add(freeAt.remove() + ms);
        }
        return freeAt.remove();
    }
}
