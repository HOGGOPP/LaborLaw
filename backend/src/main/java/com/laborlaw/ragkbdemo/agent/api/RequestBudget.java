package com.laborlaw.ragkbdemo.agent.api;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Share one instance across workers and retries. Never start a fresh budget on fallback. */
public final class RequestBudget {
    private final LongSupplier nanoTime;
    private final long started;
    private final long totalNanos;

    public static RequestBudget start(Duration total) {
        return new RequestBudget(total, System::nanoTime);
    }

    RequestBudget(Duration total, LongSupplier nanoTime) {
        if (total == null || total.isNegative() || total.isZero()) {
            throw new IllegalArgumentException("total must be positive");
        }
        this.totalNanos = total.toNanos();
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.started = nanoTime.getAsLong();
    }

    public long remainingNanos() {
        // Subtract readings before comparing so signed nanoTime wraparound is harmless.
        long elapsed = nanoTime.getAsLong() - started;
        return Math.max(0, totalNanos - elapsed);
    }

    public Duration remaining() { return Duration.ofNanos(remainingNanos()); }

    /** Round down. Skip the call at zero, as some clients interpret zero as unlimited. */
    public long remainingMillis() { return TimeUnit.NANOSECONDS.toMillis(remainingNanos()); }

    public boolean isExpired() { return remainingNanos() == 0; }

    public Duration cap(Duration operationLimit) {
        if (operationLimit.isNegative()) throw new IllegalArgumentException("negative operation limit");
        Duration left = remaining();
        return left.compareTo(operationLimit) < 0 ? left : operationLimit;
    }
}
