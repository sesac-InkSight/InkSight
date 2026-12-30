package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimiterTest {
    @Test
    void allowsUpToTheLimitPerKeyThenAllowsAgainAfterTheWindow() {
        AtomicLong now = new AtomicLong();
        RateLimiter limiter = new RateLimiter(2, Duration.ofHours(1), now::get);

        assertThat(limiter.allow("a")).isTrue();
        assertThat(limiter.allow("a")).isTrue();
        assertThat(limiter.allow("a")).isFalse(); // 한도를 넘으면 거절한다
        assertThat(limiter.allow("b")).isTrue(); // 다른 키는 따로 센다

        now.addAndGet(Duration.ofHours(1).toNanos());
        assertThat(limiter.allow("a")).isTrue(); // 시간이 지나면 다시 받는다
    }
}
