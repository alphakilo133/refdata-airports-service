package net.simforge.refdata.airports.service.chartfox;

import java.util.Map;
import java.util.concurrent.*;

/**
 * One thread that starts its tasks not more often than once in the interval. Requests for the same key share one task.
 * A caller that waits too long gets 503, the task stays in the queue.
 */
class PacedQueue {
    private final long intervalMs;
    private final ExecutorService executor;
    private final Map<String, CompletableFuture<Object>> inFlight = new ConcurrentHashMap<>();

    private long lastStart;               // the thread of the executor only
    private volatile long pausedUntil;

    PacedQueue(final String name, final long intervalMs) {
        this.intervalMs = intervalMs;
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            final Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    @SuppressWarnings("unchecked")
    <T> T run(final String key, final Callable<T> task, final long waitMs) {
        final CompletableFuture<Object> created = new CompletableFuture<>();
        final CompletableFuture<Object> existing = inFlight.putIfAbsent(key, created);
        final CompletableFuture<Object> future = existing != null ? existing : created;
        if (existing == null) {
            executor.execute(() -> execute(key, task, created));
        }
        try {
            return (T) future.get(Math.max(waitMs, 0), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw ChartException.unavailable("The queue is long, ask again", 10);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ChartException.unavailable("Interrupted", 10);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ChartException) {
                throw (ChartException) e.getCause();
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * No task starts during this time (the answer 429 of the other side).
     */
    void pause(final long ms) {
        pausedUntil = System.currentTimeMillis() + ms;
    }

    private void execute(final String key, final Callable<?> task, final CompletableFuture<Object> future) {
        Object result = null;
        Throwable failure = null;
        try {
            long wait;
            while ((wait = Math.max(lastStart + intervalMs, pausedUntil) - System.currentTimeMillis()) > 0) {
                Thread.sleep(wait);
            }
            lastStart = System.currentTimeMillis();
            result = task.call();
        } catch (Throwable t) {
            failure = t;
        }
        inFlight.remove(key); // before the callers wake up: the next request for this key is a new task
        if (failure != null) {
            future.completeExceptionally(failure);
        } else {
            future.complete(result);
        }
    }
}
