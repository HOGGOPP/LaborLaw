package com.laborlaw.ragkbdemo.agent.api;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestBudgetTest {
    @Test
    void capsPerCallTimeoutAndSaturatesAtZeroEvenAcrossClockWrap() {
        AtomicLong clock = new AtomicLong(Long.MAX_VALUE - 100);
        RequestBudget budget = new RequestBudget(Duration.ofMillis(10), clock::get);
        assertThat(budget.remainingMillis()).isEqualTo(10);
        assertThat(budget.cap(Duration.ofMillis(3))).isEqualTo(Duration.ofMillis(3));
        clock.addAndGet(9_999_999);
        assertThat(budget.isExpired()).isFalse();
        assertThat(budget.remainingMillis()).isZero();
        assertThat(budget.cap(Duration.ofMillis(3))).isEqualTo(Duration.ofNanos(1));
        clock.incrementAndGet();
        assertThat(budget.isExpired()).isTrue();
        clock.addAndGet(1_000_000);
        assertThat(budget.remaining()).isEqualTo(Duration.ZERO);
        assertThat(budget.cap(Duration.ofSeconds(5))).isEqualTo(Duration.ZERO);
    }

    @Test
    void concurrentReadersUseOneStartTime() {
        AtomicLong clock = new AtomicLong(10);
        RequestBudget budget = new RequestBudget(Duration.ofNanos(1000), clock::get);
        clock.set(120);
        assertThat(IntStream.range(0, 100).parallel().mapToLong(i -> budget.remainingNanos()).toArray())
                .containsOnly(890L);
    }

    @Test
    void rejectsNonPositiveOrUnrepresentableDurations() {
        assertThatThrownBy(() -> RequestBudget.start(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RequestBudget.start(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RequestBudget.start(Duration.ofNanos(-1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RequestBudget.start(Duration.ofSeconds(Long.MAX_VALUE)))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> RequestBudget.start(Duration.ofSeconds(1)).cap(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
