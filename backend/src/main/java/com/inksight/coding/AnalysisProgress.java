package com.inksight.coding;

import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 결과지 분석 1건의 진행 상황(끝난 반응 수). 예상 시간은 뒤에서 기다리는 사람의 대기 시간에만 쓴다.
 * 반응은 concurrency개씩 동시에 AI에 보내므로, 전체 시간은 대략 (묶음 수 × 묶음 하나에 걸리는 시간)이다.
 */
final class AnalysisProgress {
    private final int total;
    private final int concurrency;
    private final long startedAt;
    private final AtomicInteger done = new AtomicInteger();

    AnalysisProgress(int total, int concurrency, long startedAt) {
        this.total = total;
        this.concurrency = Math.max(1, concurrency);
        this.startedAt = startedAt;
    }

    /** 반응 하나가 끝났다 */
    void finished() {
        done.incrementAndGet();
    }

    int total() {
        return total;
    }

    int done() {
        return done.get();
    }

    /** 끝날 때까지 남은 예상 시간. 예상보다 오래 걸리고 있으면 0 */
    long remainingMs(long msPerRound, long now) {
        return Math.max(0, rounds(total, concurrency) * msPerRound - (now - startedAt));
    }

    /** 반응을 concurrency개씩 보낼 때의 묶음 수 */
    static int rounds(int total, int concurrency) {
        return (total + concurrency - 1) / concurrency;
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
