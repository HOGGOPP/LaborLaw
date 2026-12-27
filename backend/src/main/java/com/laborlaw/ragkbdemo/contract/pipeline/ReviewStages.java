package com.laborlaw.ragkbdemo.contract.pipeline;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.Failure;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.BUDGET_EXCEEDED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.INTERNAL_ERROR;

/** One request, one interruptible worker. Stage deadlines use the same countdown as every agent. */
final class ReviewStages implements AutoCloseable {
    private final RequestBudget budget;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "contract-review");
        thread.setDaemon(true);
        return thread;
    });

    ReviewStages(RequestBudget budget) {
        this.budget = budget;
    }

    Stage start(Duration limit, Duration reserved) {
        // Stop when the total reaches this value. Submission and queue time count against the cap.
        long stopAt = Math.max(reserved.toNanos(), budget.remainingNanos() - limit.toNanos());
        return new Stage(stopAt);
    }

    final class Stage {
        private final long stopAt;

        private Stage(long stopAt) {
            this.stopAt = stopAt;
        }

        private long leftNanos() {
            return budget.remainingNanos() - stopAt;
        }

        private void checkBeforeCall() {
            if (Thread.currentThread().isInterrupted() || leftNanos() < TimeUnit.MILLISECONDS.toNanos(1)) {
                throw BUDGET_EXCEEDED.failure();
            }
        }

        <T> T call(Supplier<T> action) {
            checkBeforeCall();
            Future<T> pending = worker.submit(() -> {
                checkBeforeCall();
                return action.get();
            });
            try {
                T result = pending.get(leftNanos(), TimeUnit.NANOSECONDS);
                if (leftNanos() <= 0) throw BUDGET_EXCEEDED.failure();
                return result;
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                throw BUDGET_EXCEEDED.failure();
            } catch (TimeoutException | CancellationException ignored) {
                throw BUDGET_EXCEEDED.failure();
            } catch (ExecutionException ex) {
                if (leftNanos() <= 0) throw BUDGET_EXCEEDED.failure();
                // Agents may join futures internally. Keep only the public code, never the cause chain.
                Throwable cause = ex.getCause();
                while (cause instanceof CompletionException || cause instanceof ExecutionException) {
                    cause = cause.getCause();
                }
                if (cause instanceof Failure failure) throw failure.code().failure();
                if (cause instanceof TimeoutException || cause instanceof InterruptedException
                        || cause instanceof CancellationException) {
                    throw BUDGET_EXCEEDED.failure();
                }
                throw INTERNAL_ERROR.failure();
            } finally {
                pending.cancel(true);
            }
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
