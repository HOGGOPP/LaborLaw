package com.laborlaw.ragkbdemo.contract.risk;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.TIMEOUT;

/** Request-local pool. Bounded batches retain input order and completed siblings on timeout. */
final class ReviewCalls implements AutoCloseable {
    record Outcome<T>(T value, ReasonCode error) {
        static <T> Outcome<T> failed(ReasonCode reason) { return new Outcome<>(null, reason); }
    }

    private final int concurrency;
    private final ExecutorService executor;
    private final RequestBudget parent;
    private final RequestBudget stage;

    ReviewCalls(ContractReviewProperties properties, RequestBudget parent) {
        this.parent = parent;
        stage = RequestBudget.start(properties.getReviewBudget());
        concurrency = Math.min(2, Math.max(1, properties.getMaxConcurrency()));
        executor = Executors.newFixedThreadPool(concurrency, runnable -> {
            var thread = new Thread(runnable, "contract-review");
            thread.setDaemon(true);
            return thread;
        });
    }

    <I, O> List<Outcome<O>> map(List<I> items, Duration limit, ReasonCode failure,
                                BiFunction<I, RequestBudget, O> work) {
        List<Outcome<O>> results = new ArrayList<>(Collections.nCopies(items.size(), Outcome.failed(TIMEOUT)));
        for (int start = 0; start < items.size(); start += concurrency) {
            var remaining = parent.cap(stage.cap(limit));
            if (remaining.toMillis() == 0 || Thread.currentThread().isInterrupted()) break;
            var budget = RequestBudget.start(remaining);
            var batch = items.subList(start, Math.min(start + concurrency, items.size()));
            var completed = new ExecutorCompletionService<Outcome<O>>(executor);
            List<Future<Outcome<O>>> tasks = new ArrayList<>();
            for (I item : batch) {
                tasks.add(completed.submit(() -> {
                    if (budget.remainingMillis() == 0 || parent.remainingMillis() == 0) return Outcome.failed(TIMEOUT);
                    O value = work.apply(item, budget);
                    if (budget.isExpired() || parent.isExpired()) return Outcome.failed(TIMEOUT);
                    return value == null ? Outcome.failed(failure) : new Outcome<>(value, null);
                }));
            }
            try {
                // Surface an index mismatch immediately even when a preceding query is still in flight.
                for (int i = 0; i < tasks.size(); i++) {
                    var future = completed.poll(budget.remainingNanos(), TimeUnit.NANOSECONDS);
                    if (future == null) break;
                    int index = start + tasks.indexOf(future);
                    try {
                        results.set(index, future.get());
                    } catch (ExecutionException ex) {
                        results.set(index, Outcome.failed(classify(ex.getCause(), failure)));
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } finally {
                tasks.forEach(task -> task.cancel(true));
            }
        }
        return results;
    }

    private static ReasonCode classify(Throwable cause, ReasonCode fallback) {
        if (cause instanceof Error error) throw error;
        if (cause instanceof ContractReviewErrorCode.Failure fatal) throw fatal;
        String code = cause instanceof RagRetrievalException e ? e.getDiagnosticCode()
                : cause instanceof ChatGenerationException e ? e.getDiagnosticCode() : null;
        return diagnostic(code, fallback);
    }

    static ReasonCode diagnostic(String code, ReasonCode fallback) {
        if (code != null && (code.endsWith("_TIMEOUT") || code.endsWith("_CANCELLED"))) return TIMEOUT;
        return fallback;
    }

    @Override
    public void close() { executor.shutdownNow(); }
}
