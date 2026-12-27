package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** A shrinking operation timeout. Queue time counts, and the request clock always wins. */
public final class StepBudget {
    private final RequestBudget request;
    private final long started = System.nanoTime();
    private final long limitNanos;

    public StepBudget(RequestBudget request, Duration limit) {
        this.request = Objects.requireNonNull(request);
        if (limit.isZero() || limit.isNegative()) throw new IllegalArgumentException("positive timeout required");
        this.limitNanos = request.cap(limit).toNanos();
    }

    public RequestBudget request() { return request; }

    public long remainingNanos() {
        long left = limitNanos - (System.nanoTime() - started);
        return Math.max(0L, Math.min(left, request.remainingNanos()));
    }

    public Duration remaining() { return Duration.ofNanos(remainingNanos()); }
    public long remainingMillis() { return TimeUnit.NANOSECONDS.toMillis(remainingNanos()); }
    public long elapsedMillis() { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }
}
