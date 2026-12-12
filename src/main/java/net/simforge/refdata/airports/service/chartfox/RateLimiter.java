package net.simforge.refdata.airports.service.chartfox;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Not more than 5 requests a second, 20 a minute and 100 an hour from one IP address. Refused requests are not counted.
 */
@Component
public class RateLimiter {
    private static final long[][] LIMITS = {
            // window (ms), requests
            {1_000, 5},
            {60_000, 20},
            {3_600_000, 100},
    };
    private static final long LONGEST_WINDOW_MS = 3_600_000;

    private final LongSupplier clock;
    private final Map<String, Deque<Long>> requests = new HashMap<>(); // the oldest first

    @Autowired
    public RateLimiter() {
        this(System::currentTimeMillis);
    }

    RateLimiter(final LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * @return 0 when the request is allowed (and counted), else the seconds to wait
     */
    public synchronized int acquire(final String ip) {
        final long now = clock.getAsLong();
        final Deque<Long> times = requests.computeIfAbsent(ip, key -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.peekFirst() >= LONGEST_WINDOW_MS) {
            times.pollFirst();
        }
        long waitMs = 0;
        for (final long[] limit : LIMITS) {
            long count = 0;
            long oldest = now;
            for (final long time : times) {
                if (now - time < limit[0]) {
                    count++;
                    oldest = Math.min(oldest, time);
                }
            }
            if (count >= limit[1]) {
                waitMs = Math.max(waitMs, oldest + limit[0] - now);
            }
        }
        if (waitMs > 0) {
            return (int) ((waitMs + 999) / 1000);
        }
        times.addLast(now);
        return 0;
    }

    @Scheduled(fixedDelay = 600_000)
    synchronized void forgetIdle() {
        final long now = clock.getAsLong();
        requests.values().removeIf(times -> times.isEmpty() || now - times.peekLast() >= LONGEST_WINDOW_MS);
    }
}
