package net.simforge.refdata.airports.service.chartfox;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RateLimiterTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final RateLimiter limiter = new RateLimiter(now::get);

    @Test
    void fiveASecond() {
        for (int i = 0; i < 5; i++) {
            assertEquals(0, limiter.acquire("a"));
        }
        assertEquals(1, limiter.acquire("a"));
        assertEquals(0, limiter.acquire("b"));

        now.addAndGet(1000);
        assertEquals(0, limiter.acquire("a"));
    }

    @Test
    void twentyAMinute() {
        for (int i = 0; i < 20; i++) {
            assertEquals(0, limiter.acquire("a"));
            now.addAndGet(1000);
        }
        assertEquals(40, limiter.acquire("a"));

        now.addAndGet(40_000);
        assertEquals(0, limiter.acquire("a"));
    }

    @Test
    void aHundredAnHour() {
        for (int i = 0; i < 100; i++) {
            assertEquals(0, limiter.acquire("a"));
            now.addAndGet(4000);
        }
        assertEquals(3200, limiter.acquire("a"));
    }
}
