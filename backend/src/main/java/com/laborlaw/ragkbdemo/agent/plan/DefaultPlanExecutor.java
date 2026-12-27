package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.PlanExecutor;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.laborlaw.ragkbdemo.agent.api.AgentTrace.StepType;
import static com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE;
import static com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE;

public final class DefaultPlanExecutor implements PlanExecutor {
    @FunctionalInterface
    public interface Retrieval {
        RagRetrievalResult retrieve(RagRetrievalRequest request, StepBudget timeout) throws Exception;
    }

    @FunctionalInterface
    public interface Parameters {
        // The coordinator must resolve only authorized values for this item and rule.
        Map<MissingParam.Key, String> resolve(AgentPlan.Item item, QaAskPreparation preparation);
    }

    /** Freeze evidence once, generate and verify. Return only the additional generation/verification steps. */
    @FunctionalInterface
    public interface Finisher {
        AgentOutcome finish(Execution execution, RequestBudget budget);
    }

    /** Internal only. No item in failures may support a conclusion. */
    public record Execution(AgentPlan plan, QaAskPreparation preparation, EvidenceMerger.Merged evidence,
                            Map<String, ToolResult> tools, Map<String, QaAskDiagnostic> failures) {
        @Override public String toString() { return "Execution[redacted]"; }
    }

    private final AgentProperties properties;
    private final QaAskProperties qa;
    private final PlanValidator validator;
    private final Duration stepLimit;
    private final Retrieval retrieval;
    private final EvidenceMerger merger;
    private final ToolRegistry tools;
    private final Parameters parameters;
    private final Finisher finisher;

    public DefaultPlanExecutor(AgentProperties properties, QaAskProperties qa, PlanValidator validator,
                               Duration stepLimit, Retrieval retrieval, EvidenceMerger merger,
                               ToolRegistry tools, Parameters parameters, Finisher finisher) {
        this.properties = Objects.requireNonNull(properties);
        this.qa = Objects.requireNonNull(qa);
        this.validator = Objects.requireNonNull(validator);
        if (stepLimit.toMillis() < 1) throw new IllegalArgumentException("step limit below one millisecond");
        this.stepLimit = stepLimit;
        this.retrieval = Objects.requireNonNull(retrieval);
        this.merger = Objects.requireNonNull(merger);
        this.tools = Objects.requireNonNull(tools);
        this.parameters = Objects.requireNonNull(parameters);
        this.finisher = Objects.requireNonNull(finisher);
    }

    @Override
    public AgentOutcome execute(AgentPlan plan, QaAskPreparation preparation, String jurisdictionCode,
                                LocalDate asOfDate, RequestBudget budget) {
        validator.checkQuestion(preparation.redactedQuestion());
        validator.validate(plan);
        AgentPlan effectivePlan = properties.isToolsEnabled() ? plan : stripTools(plan);
        Run run = new Run(effectivePlan, preparation, budget);
        try {
            run.retrieve(jurisdictionCode, asOfDate);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return run.terminal(RETRIEVAL_SEARCH_UNAVAILABLE);
        } catch (ExecutionException | TimeoutException | IllegalArgumentException failure) {
            return run.terminal(RETRIEVAL_SEARCH_UNAVAILABLE);
        } catch (RagRetrievalException failure) {
            return run.terminal(diagnostic(failure.getDiagnosticCode()));
        } finally {
            run.pool.shutdownNow();
        }
        if (budget.remainingMillis() == 0) return run.terminal(RETRIEVAL_SEARCH_UNAVAILABLE);
        if (run.failures.size() == plan.items().size()) {
            return run.terminal(run.failures.get(plan.items().get(0).itemId()));
        }
        EvidenceMerger.Merged merged;
        try {
            merged = merger.merge(plan, run.hits);
        } catch (IllegalArgumentException invalidEvidence) {
            return run.terminal(RETRIEVAL_SEARCH_UNAVAILABLE);
        }
        if (merged.hits().isEmpty()) return run.terminal(null);
        return run.finish(merged);
    }

    private static AgentPlan stripTools(AgentPlan plan) {
        if (plan.items().stream().noneMatch(item -> item.toolRule() != null)) return plan;
        return new AgentPlan(plan.items().stream()
                .map(item -> item.toolRule() == null ? item
                        : new AgentPlan.Item(item.itemId(), item.redactedQuestion(), item.dependsOn(), null))
                .toList());
    }

    private record Key(String query, String jurisdiction, LocalDate date) {
        static Key of(AgentPlan.Item item, String jurisdiction, LocalDate date) {
            return new Key(DefaultAgentRouter.normalize(item.redactedQuestion())
                    .replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT),
                    jurisdiction.strip().toUpperCase(Locale.ROOT), date);
        }
    }

    private record Fetch(List<RagRetrievalHit> hits, QaAskDiagnostic failure, long elapsed) { }

    private static QaAskDiagnostic diagnostic(String code) {
        return code != null && code.startsWith("EMBEDDING_")
                ? RETRIEVAL_EMBEDDING_UNAVAILABLE : RETRIEVAL_SEARCH_UNAVAILABLE;
    }

    private Fetch fetch(Key key, StepBudget step) throws Exception {
        try {
            if (step.remainingMillis() == 0) throw new TimeoutException();
            RagRetrievalResult result = retrieval.retrieve(new RagRetrievalRequest(key.query, qa.getTopK(),
                    qa.getMinScore(), key.jurisdiction, key.date), step);
            if (step.remainingNanos() == 0) throw new TimeoutException();
            if (result.degraded()) return failedFetch(result.diagnosticCode(), step);
            return new Fetch(result.hits(), null, step.elapsedMillis());
        } catch (RagRetrievalException failure) {
            return failedFetch(failure.getDiagnosticCode(), step);
        } catch (TimeoutException | java.net.SocketTimeoutException timeout) {
            return new Fetch(List.of(), RETRIEVAL_SEARCH_UNAVAILABLE, step.elapsedMillis());
        }
    }

    private Fetch failedFetch(String code, StepBudget step) {
        if (!"EMBEDDING_UNAVAILABLE".equals(code) && !"SEARCH_UNAVAILABLE".equals(code)) {
            throw new RagRetrievalException(code, "critical retrieval error");
        }
        return new Fetch(List.of(), diagnostic(code), step.elapsedMillis());
    }

    /** All mutable state belongs to one request. Only the calling thread writes the cache and trace. */
    private final class Run {
        private final AgentPlan plan;
        private final QaAskPreparation preparation;
        private final RequestBudget budget;
        private final int concurrency = properties.getMaxConcurrency();
        private final ExecutorService pool = Executors.newFixedThreadPool(concurrency, task -> {
            Thread worker = new Thread(task, "agent-plan-step");
            worker.setDaemon(true);
            return worker;
        });
        private final Map<Key, Fetch> cache = new HashMap<>();
        private final Map<String, List<RagRetrievalHit>> hits = new HashMap<>();
        private final Map<String, ToolResult> results = new HashMap<>();
        private final Map<String, QaAskDiagnostic> failures = new HashMap<>();
        private final List<AgentTrace.Step> steps = new ArrayList<>();

        Run(AgentPlan plan, QaAskPreparation preparation, RequestBudget budget) {
            this.plan = plan;
            this.preparation = preparation;
            this.budget = budget;
        }

        void retrieve(String jurisdiction, LocalDate date)
                throws InterruptedException, ExecutionException, TimeoutException {
            Set<String> done = new HashSet<>();
            while (done.size() < plan.items().size()) {
                if (budget.remainingMillis() == 0) throw new TimeoutException();
                Map<AgentPlan.Item, Key> ready = new LinkedHashMap<>();
                for (AgentPlan.Item item : plan.items()) {
                    if (done.contains(item.itemId()) || !done.containsAll(item.dependsOn())) continue;
                    if (item.dependsOn().stream().anyMatch(failures::containsKey)) {
                        fail(item.itemId(), RETRIEVAL_SEARCH_UNAVAILABLE);
                        done.add(item.itemId());
                        continue;
                    }
                    ready.put(item, Key.of(item, jurisdiction, date));
                    if (ready.size() == concurrency) break;
                }
                batch(ready);
                for (var entry : ready.entrySet()) {
                    AgentPlan.Item item = entry.getKey();
                    String id = item.itemId();
                    Fetch result = cache.get(entry.getValue());
                    if (result.failure != null) {
                        fail(id, result.failure);
                    } else {
                        hits.put(id, result.hits);
                        if (properties.isToolsEnabled() && item.toolRule() != null) invoke(item);
                    }
                    done.add(id);
                }
            }
        }

        void fail(String id, QaAskDiagnostic diagnostic) {
            failures.put(id, diagnostic);
            steps.add(new AgentTrace.Step(StepType.FALLBACK, id, null, null, 0));
        }

        void batch(Map<AgentPlan.Item, Key> ready) throws InterruptedException, ExecutionException {
            var completion = new ExecutorCompletionService<Fetch>(pool);
            Map<Future<Fetch>, Key> pending = new LinkedHashMap<>();
            Map<Key, StepBudget> timers = new HashMap<>();
            try {
                for (Key key : ready.values()) {
                    if (cache.containsKey(key) || timers.containsKey(key)) continue;
                    StepBudget step = new StepBudget(budget, stepLimit);
                    timers.put(key, step);
                    pending.put(completion.submit(() -> fetch(key, step)), key);
                }
                while (!pending.isEmpty()) {
                    // Deadlines are in submission order. Any hard error cancels even an earlier slow call.
                    var first = pending.entrySet().iterator().next();
                    StepBudget timer = timers.get(first.getValue());
                    Future<Fetch> completed = completion.poll(timer.remainingNanos(), TimeUnit.NANOSECONDS);
                    if (completed == null) {
                        first.getKey().cancel(true);
                        cache.put(first.getValue(), new Fetch(List.of(), RETRIEVAL_SEARCH_UNAVAILABLE,
                                timer.elapsedMillis()));
                        pending.remove(first.getKey());
                        continue;
                    }
                    Key key = pending.remove(completed);
                    if (key == null) continue; // Cancellation may also enqueue a completion.
                    try {
                        cache.put(key, completed.get());
                    } catch (ExecutionException failure) {
                        if (failure.getCause() instanceof RagRetrievalException critical) throw critical;
                        throw failure;
                    }
                }
            } finally {
                pending.keySet().forEach(task -> task.cancel(true));
                ready.forEach((item, key) -> {
                    StepBudget timer = timers.remove(key);
                    Fetch result = cache.get(key);
                    long elapsed = timer == null ? 0 : result == null ? timer.elapsedMillis() : result.elapsed;
                    steps.add(new AgentTrace.Step(StepType.RETRIEVE, item.itemId(), null,
                            result == null || result.failure != null ? null : result.hits.size(), elapsed));
                });
            }
        }

        void invoke(AgentPlan.Item item) throws InterruptedException, ExecutionException, TimeoutException {
            StepBudget step = new StepBudget(budget, stepLimit);
            if (step.remainingMillis() == 0) throw new TimeoutException();
            Future<ToolResult> pending = pool.submit(() -> {
                var input = new ToolRegistry.ToolInvocation(item.itemId(), item.toolRule(),
                        parameters.resolve(item, preparation));
                if (step.remainingMillis() == 0) throw new TimeoutException();
                return tools.invoke(input, budget);
            });
            try {
                ToolResult result = pending.get(step.remainingNanos(), TimeUnit.NANOSECONDS);
                if (result == null || result.rule() != item.toolRule() || result.missingParams().stream()
                        .anyMatch(p -> !item.itemId().equals(p.itemId()) || p.tool() != item.toolRule().tool())) {
                    throw new IllegalArgumentException("tool result mismatch");
                }
                results.put(item.itemId(), result);
            } finally {
                pending.cancel(true);
                steps.add(new AgentTrace.Step(StepType.TOOL, item.itemId(), item.toolRule().tool(),
                        null, step.elapsedMillis()));
            }
        }

        AgentOutcome terminal(QaAskDiagnostic diagnostic) {
            List<AgentOutcome.ItemResult> items = new ArrayList<>();
            List<MissingParam> missing = new ArrayList<>();
            for (AgentPlan.Item item : plan.items()) {
                String id = item.itemId();
                ToolResult result = results.get(id);
                AgentTrace.ItemStatus status = AgentTrace.ItemStatus.INSUFFICIENT;
                if (diagnostic != null || failures.containsKey(id)) {
                    status = AgentTrace.ItemStatus.FAILED;
                } else if (result != null && result.status() == ToolRegistry.Status.MISSING_PARAMS) {
                    status = AgentTrace.ItemStatus.MISSING_PARAMS;
                    missing.addAll(result.missingParams());
                }
                items.add(new AgentOutcome.ItemResult(new AgentTrace.Item(id, status, List.of()), null, result));
            }
            AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                    items.stream().map(AgentOutcome.ItemResult::item).toList(), missing);
            return new AgentOutcome(plan, items, null, trace, diagnostic,
                    budget.remainingMillis() == 0 ? AgentOutcome.FallbackReason.BUDGET_EXHAUSTED : null);
        }

        AgentOutcome finish(EvidenceMerger.Merged evidence) {
            Execution execution = new Execution(plan, preparation, evidence, Map.copyOf(results), Map.copyOf(failures));
            AgentOutcome outcome = finisher.finish(execution, budget);
            if (budget.remainingMillis() == 0) return terminal(QaAskDiagnostic.CHAT_TIMEOUT);
            AgentTrace trace = outcome.agentTrace();
            steps.addAll(trace.steps());
            AgentTrace combined = new AgentTrace(AgentTrace.Route.AGENT, trace.partial(), steps,
                    trace.items(), trace.missingParams());
            return new AgentOutcome(plan, outcome.items(), outcome.completion(), combined,
                    outcome.diagnostic(), outcome.fallbackReason());
        }
    }
}
