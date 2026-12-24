package com.inksight.common;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * 키(IP나 계정)마다 일정 시간 안에 허용하는 요청 수를 센다. 서버 메모리에만 두므로 서버를 다시 켜면 0으로 돌아가고,
 * 서버가 여러 대면 각각 센다(shortcut: 한 대로 운영한다는 가정. 여러 대가 되면 DB나 Redis로 옮긴다).
 */
public class RateLimiter {
    /** 기록해 둘 키의 상한. 넘으면 시간이 지난 키부터 지워서 메모리가 무한히 늘지 않게 한다 */
    private static final int MAX_KEYS = 10_000;

    private final int max;
    private final long windowNanos;
    private final LongSupplier nanoClock;
    private final Map<String, Deque<Long>> hits = new HashMap<>();

    public RateLimiter(int max, Duration window) {
        this(max, window, System::nanoTime);
    }

    RateLimiter(int max, Duration window, LongSupplier nanoClock) {
        this.max = max;
        this.windowNanos = window.toNanos();
        this.nanoClock = nanoClock;
    }

    /** 허용하면 이번 요청을 세고 true, 한도를 넘었으면 세지 않고 false */
    public synchronized boolean allow(String key) {
        long now = nanoClock.getAsLong();
        if (hits.size() >= MAX_KEYS) {
            hits.values().removeIf(q -> q.isEmpty() || now - q.peekLast() >= windowNanos);
        }
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() >= windowNanos) {
            q.pollFirst();
        }
        if (q.size() >= max) {
            return false;
        }
        q.addLast(now);
        return true;
    }
}
