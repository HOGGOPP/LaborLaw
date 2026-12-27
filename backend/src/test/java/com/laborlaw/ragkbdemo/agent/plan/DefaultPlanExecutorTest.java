package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Tool;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultPlanExecutorTest {
    private static final LocalDate AS_OF = LocalDate.of(2026, 7, 26);

    private final AgentProperties agentProperties = enabledProperties();
    private final QaAskProperties qaProperties = new QaAskProperties();
    private final RetrievalProperties retrievalProperties = new RetrievalProperties();
    private final PlanValidator validator = new PlanValidator(agentProperties, new QaQuestionPolicy());
    private final EvidenceMerger merger = new EvidenceMerger(qaProperties, retrievalProperties);

    @Test
    void deduplicatesRetrievalWithinOneRequestUsingNormalizedQueryJurisdictionAndDate() {
        AtomicInteger calls = new AtomicInteger();
        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> {
                    calls.incrementAndGet();
                    return RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "工伤认定申请期限三十日")));
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());

        AgentPlan sameQuery = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "  工伤认定   期限 ", List.of(), null),
                new AgentPlan.Item("i2", "工伤认定\t期限", List.of(), null)));
        AgentOutcome outcome = executor.execute(sameQuery, preparation("工伤认定问题"), "cn", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(calls.get()).isEqualTo(1);
        assertThat(outcome.diagnostic()).isNull();
        List<AgentTrace.Step> retrieveSteps = outcome.agentTrace().steps().stream()
                .filter(s -> s.type() == AgentTrace.StepType.RETRIEVE).toList();
        assertThat(retrieveSteps).hasSize(2);
        assertThat(retrieveSteps).extracting(AgentTrace.Step::hitCount).containsExactly(1, 1);
        assertThat(retrieveSteps.get(1).elapsedMs()).isZero();

        // Different date creates a separate cache key across requests / calls.
        executor.execute(new AgentPlan(List.of(new AgentPlan.Item("i1", "工伤认定 期限", List.of(), null))),
                preparation("工伤认定问题"), "CN", AS_OF.plusDays(1),
                RequestBudget.start(Duration.ofSeconds(5)));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void boundsConcurrencyToConfiguredMaxAndHonorsDependencies() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<String> order = new CopyOnWriteArrayList<>();

        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> {
                    int now = active.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    try {
                        order.add(req.question());
                        Thread.sleep(60);
                        long id = Math.abs(req.question().hashCode()) + 1L;
                        return RagRetrievalResult.success(List.of(hit(id, 10L, 0.8, "条文内容" + req.question())));
                    } finally {
                        active.decrementAndGet();
                    }
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "问题甲", List.of(), null),
                new AgentPlan.Item("i2", "问题乙", List.of(), null),
                new AgentPlan.Item("i3", "问题丙", List.of("i1"), null)));
        AgentOutcome outcome = executor.execute(plan, preparation("复合问题"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(outcome.diagnostic()).isNull();
        assertThat(peak.get()).isBetween(1, agentProperties.getMaxConcurrency());
        assertThat(order.indexOf("问题甲")).isLessThan(order.indexOf("问题丙"));
    }

    @Test
    void preservesSiblingWhenOneItemFailsTransientlyAndSkipsDependents() {
        AtomicInteger retrievedDependent = new AtomicInteger();
        AtomicReference<DefaultPlanExecutor.Execution> captured = new AtomicReference<>();

        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> {
                    if (req.question().equals("子问一")) {
                        return RagRetrievalResult.degraded("SEARCH_UNAVAILABLE");
                    }
                    if (req.question().equals("子问二")) {
                        retrievedDependent.incrementAndGet();
                    }
                    return RagRetrievalResult.success(List.of(hit(3L, 30L, 0.88, "保留子问三的证据")));
                },
                noopTools(),
                (item, prep) -> Map.of(),
                (exec, budget) -> {
                    captured.set(exec);
                    return okFinisher().finish(exec, budget);
                });

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "子问一", List.of(), null),
                new AgentPlan.Item("i2", "子问二", List.of("i1"), null),
                new AgentPlan.Item("i3", "子问三", List.of(), null)));
        AgentOutcome outcome = executor.execute(plan, preparation("混合失败问题"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(outcome.diagnostic()).isNull();
        assertThat(retrievedDependent.get()).isZero();
        assertThat(captured.get().failures()).containsOnlyKeys("i1", "i2");
        assertThat(captured.get().evidence().hits()).hasSize(1);
        assertThat(captured.get().evidence().coverage().get("i3")).hasSize(1);
        assertThat(outcome.agentTrace().steps())
                .anySatisfy(s -> {
                    assertThat(s.type()).isEqualTo(AgentTrace.StepType.RETRIEVE);
                    assertThat(s.itemId()).isEqualTo("i1");
                    assertThat(s.hitCount()).isNull();
                })
                .anySatisfy(s -> {
                    assertThat(s.type()).isEqualTo(AgentTrace.StepType.FALLBACK);
                    assertThat(s.itemId()).isEqualTo("i1");
                })
                .anySatisfy(s -> {
                    assertThat(s.type()).isEqualTo(AgentTrace.StepType.FALLBACK);
                    assertThat(s.itemId()).isEqualTo("i2");
                });
    }

    @Test
    void returnsTerminalFailureWhenAllItemsFailOrCriticalErrorCancelsSibling() throws InterruptedException {
        AtomicBoolean finisherCalled = new AtomicBoolean();
        DefaultPlanExecutor allFailed = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.degraded("EMBEDDING_UNAVAILABLE"),
                noopTools(),
                (item, prep) -> Map.of(),
                (exec, budget) -> {
                    finisherCalled.set(true);
                    return okFinisher().finish(exec, budget);
                });

        AgentPlan twoItems = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "问题一", List.of(), null),
                new AgentPlan.Item("i2", "问题二", List.of(), null)));
        AgentOutcome allOutcome = allFailed.execute(twoItems, preparation("全失败"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(finisherCalled).isFalse();
        assertThat(allOutcome.diagnostic()).isEqualTo(QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE);
        assertThat(allOutcome.completion()).isNull();
        assertThat(allOutcome.agentTrace().items())
                .extracting(AgentTrace.Item::status)
                .containsExactly(AgentTrace.ItemStatus.FAILED, AgentTrace.ItemStatus.FAILED);

        CountDownLatch siblingStarted = new CountDownLatch(1);
        CountDownLatch siblingInterrupted = new CountDownLatch(1);
        CountDownLatch siblingHold = new CountDownLatch(1);
        DefaultPlanExecutor critical = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> {
                    if (req.question().equals("问题一")) {
                        if (!siblingStarted.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("sibling did not start");
                        }
                        throw new RagRetrievalException("SEARCH_CONFIGURATION_ERROR", "bad config");
                    }
                    siblingStarted.countDown();
                    try {
                        siblingHold.await();
                        return RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "不会用到")));
                    } catch (InterruptedException interrupted) {
                        siblingInterrupted.countDown();
                        throw interrupted;
                    }
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());

        AgentOutcome criticalOutcome = critical.execute(twoItems, preparation("关键错误"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(criticalOutcome.diagnostic()).isEqualTo(QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE);
        assertThat(siblingInterrupted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void distinguishesEmptyHitsAndMissingToolParamsFromFailures() {
        AtomicBoolean finisherCalled = new AtomicBoolean();
        MissingParam missing = new MissingParam("i1", Tool.CALC_SEVERANCE, MissingParam.Key.MONTHLY_WAGE, true);
        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.success(List.of()),
                (invocation, budget) -> new ToolResult(Status.MISSING_PARAMS, Rule.ART_47_N, null, null, null, List.of(missing)),
                (item, prep) -> Map.of(),
                (exec, budget) -> {
                    finisherCalled.set(true);
                    return okFinisher().finish(exec, budget);
                });

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "经济补偿金怎么算", List.of(), Rule.ART_47_N),
                new AgentPlan.Item("i2", "其他劳动法规则", List.of(), null)));
        AgentOutcome outcome = executor.execute(plan, preparation("缺证缺参"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));

        assertThat(finisherCalled).isFalse();
        assertThat(outcome.diagnostic()).isNull();
        assertThat(outcome.agentTrace().items())
                .extracting(AgentTrace.Item::status)
                .containsExactly(AgentTrace.ItemStatus.MISSING_PARAMS, AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(outcome.agentTrace().missingParams()).containsExactly(missing);
        assertThat(outcome.agentTrace().steps())
                .filteredOn(s -> s.type() == AgentTrace.StepType.RETRIEVE)
                .extracting(AgentTrace.Step::hitCount)
                .containsExactly(0, 0);
    }

    @Test
    void cancelsTimedOutStepWhileKeepingFastSiblingAndRespectsRequestBudget() throws InterruptedException {
        CountDownLatch slowInterrupted = new CountDownLatch(1);
        CountDownLatch slowHold = new CountDownLatch(1);
        DefaultPlanExecutor executor = executor(
                Duration.ofMillis(120),
                (req, timeout) -> {
                    if (req.question().equals("慢查询")) {
                        try {
                            slowHold.await();
                            return RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "慢结果")));
                        } catch (InterruptedException interrupted) {
                            slowInterrupted.countDown();
                            throw interrupted;
                        }
                    }
                    return RagRetrievalResult.success(List.of(hit(2L, 20L, 0.9, "快结果")));
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "慢查询", List.of(), null),
                new AgentPlan.Item("i2", "快查询", List.of(), null)));
        AgentOutcome outcome = executor.execute(plan, preparation("超时降级"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(3)));

        assertThat(outcome.diagnostic()).isNull();
        assertThat(slowInterrupted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(outcome.agentTrace().steps())
                .anySatisfy(s -> {
                    assertThat(s.type()).isEqualTo(AgentTrace.StepType.FALLBACK);
                    assertThat(s.itemId()).isEqualTo("i1");
                });

        // Expired request budget stops before calling retrieval.
        AtomicInteger retrievalCalls = new AtomicInteger();
        DefaultPlanExecutor expiredExecutor = executor(
                Duration.ofSeconds(1),
                (req, timeout) -> {
                    retrievalCalls.incrementAndGet();
                    return RagRetrievalResult.success(List.of());
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());
        RequestBudget tiny = RequestBudget.start(Duration.ofNanos(1));
        AgentOutcome exhausted = expiredExecutor.execute(
                new AgentPlan(List.of(new AgentPlan.Item("i1", "查询", List.of(), null))),
                preparation("预算耗尽"), "CN", AS_OF, tiny);

        assertThat(retrievalCalls.get()).isZero();
        assertThat(exhausted.diagnostic()).isEqualTo(QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE);
        assertThat(exhausted.fallbackReason()).isEqualTo(AgentOutcome.FallbackReason.BUDGET_EXHAUSTED);
    }

    @Test
    void recordsToolStepWithoutLeakingRawParametersAndRejectsMismatchedToolResult() {
        String secretWage = "98765.43";
        AtomicReference<RequestBudget> toolBudget = new AtomicReference<>();
        AtomicReference<String> executionToString = new AtomicReference<>();
        RequestBudget requestBudget = RequestBudget.start(Duration.ofSeconds(5));

        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "经济补偿标准条文"))),
                (invocation, budget) -> {
                    toolBudget.set(budget);
                    assertThat(invocation.params()).containsEntry(MissingParam.Key.MONTHLY_WAGE, secretWage);
                    return new ToolResult(Status.CALCULATED, Rule.ART_47_N,
                            new BigDecimal("197530.86"), new BigDecimal("2"), null, List.of());
                },
                (item, prep) -> Map.of(MissingParam.Key.MONTHLY_WAGE, secretWage, MissingParam.Key.SERVICE_MONTHS, "24"),
                (exec, budget) -> {
                    executionToString.set(exec.toString());
                    return okFinisher().finish(exec, budget);
                });

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", "请计算经济补偿金", List.of(), Rule.ART_47_N)));
        AgentOutcome outcome = executor.execute(plan, preparation("用户原始隐私文本"), "CN", AS_OF, requestBudget);

        assertThat(outcome.diagnostic()).isNull();
        assertThat(toolBudget.get()).isSameAs(requestBudget);
        assertThat(executionToString.get()).doesNotContain(secretWage, "用户原始隐私文本");
        assertThat(outcome.agentTrace().steps()).anySatisfy(s -> {
            assertThat(s.type()).isEqualTo(AgentTrace.StepType.TOOL);
            assertThat(s.itemId()).isEqualTo("i1");
            assertThat(s.tool()).isEqualTo(Tool.CALC_SEVERANCE);
            assertThat(s.hitCount()).isNull();
        });
        assertThat(outcome.agentTrace().toString()).doesNotContain(secretWage, "用户原始隐私文本", "197530.86");

        // Mismatched rule returned by tool becomes a safe terminal failure.
        DefaultPlanExecutor mismatched = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "条文"))),
                (invocation, budget) -> new ToolResult(Status.CALCULATED, Rule.ART_87_2N,
                        BigDecimal.TEN, BigDecimal.ONE, null, List.of()),
                (item, prep) -> Map.of(),
                okFinisher());
        AgentOutcome badOutcome = mismatched.execute(plan, preparation("正常问题"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5)));
        assertThat(badOutcome.diagnostic()).isEqualTo(QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE);
    }

    @Test
    void enforcesPolicyBeforeExecutionAndMapsBudgetExpiryDuringFinish() {
        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> {
                    throw new AssertionError("retrieval must not run on prohibited question");
                },
                noopTools(),
                (item, prep) -> Map.of(),
                okFinisher());

        AgentPlan plan = new AgentPlan(List.of(new AgentPlan.Item("i1", "劳动仲裁", List.of(), null)));
        assertThatThrownBy(() -> executor.execute(plan, preparation("教我伪造考勤记录"), "CN", AS_OF,
                RequestBudget.start(Duration.ofSeconds(5))))
                .isInstanceOf(PlanValidator.Refused.class);

        DefaultPlanExecutor slowFinisher = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "有效证据"))),
                noopTools(),
                (item, prep) -> Map.of(),
                (exec, budget) -> {
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return okFinisher().finish(exec, budget);
                });
        AgentOutcome timeoutOutcome = slowFinisher.execute(plan, preparation("合法问题"), "CN", AS_OF,
                RequestBudget.start(Duration.ofMillis(120)));
        assertThat(timeoutOutcome.diagnostic()).isEqualTo(QaAskDiagnostic.CHAT_TIMEOUT);
        assertThat(timeoutOutcome.fallbackReason()).isEqualTo(AgentOutcome.FallbackReason.BUDGET_EXHAUSTED);
    }

    @Test
    void stripsToolRulesAndSkipsToolInvocationWhenToolsDisabledWhileKeepingRoutingIdentical() {
        String calculationQuestion = "工作一年，帮我算经济补偿金";
        RequestBudget budget = RequestBudget.start(Duration.ofSeconds(5));
        AgentProperties toolsOn = enabledProperties();
        toolsOn.setToolsEnabled(true);
        agentProperties.setToolsEnabled(false);

        assertThat(new DefaultAgentRouter(agentProperties).route(calculationQuestion, budget))
                .isEqualTo(new DefaultAgentRouter(toolsOn).route(calculationQuestion, budget))
                .isEqualTo(AgentTrace.Route.AGENT);

        AtomicReference<DefaultPlanExecutor.Execution> captured = new AtomicReference<>();
        DefaultPlanExecutor executor = executor(
                Duration.ofSeconds(2),
                (req, timeout) -> RagRetrievalResult.success(List.of(hit(1L, 10L, 0.9, "经济补偿标准条文"))),
                noopTools(),
                (item, prep) -> {
                    throw new AssertionError("unexpected parameter resolution");
                },
                (exec, reqBudget) -> {
                    captured.set(exec);
                    return okFinisher().finish(exec, reqBudget);
                });

        AgentPlan plan = new AgentPlan(List.of(
                new AgentPlan.Item("i1", calculationQuestion, List.of(), Rule.ART_47_N),
                new AgentPlan.Item("i2", "2026年3月4日发生工伤，单位申请工伤认定最迟到哪天？", List.of(),
                        Rule.INJURY_EMPLOYER_30_DAYS),
                new AgentPlan.Item("i3", "其他劳动法规则", List.of(), null)));

        AgentOutcome outcome = executor.execute(plan, preparation(calculationQuestion), "CN", AS_OF, budget);

        assertThat(outcome.diagnostic()).isNull();
        assertThat(outcome.plan().items()).allMatch(item -> item.toolRule() == null);
        assertThat(captured.get().plan().items()).allMatch(item -> item.toolRule() == null);
        assertThat(captured.get().tools()).isEmpty();
        assertThat(outcome.agentTrace().steps()).noneMatch(step -> step.type() == AgentTrace.StepType.TOOL);
        assertThat(outcome.agentTrace().items())
                .extracting(AgentTrace.Item::status)
                .containsExactly(AgentTrace.ItemStatus.ANSWERED, AgentTrace.ItemStatus.ANSWERED,
                        AgentTrace.ItemStatus.ANSWERED);
    }

    private DefaultPlanExecutor executor(Duration stepLimit, DefaultPlanExecutor.Retrieval retrieval,
                                         ToolRegistry tools, DefaultPlanExecutor.Parameters parameters,
                                         DefaultPlanExecutor.Finisher finisher) {
        return new DefaultPlanExecutor(agentProperties, qaProperties, validator, stepLimit,
                retrieval, merger, tools, parameters, finisher);
    }

    private static AgentProperties enabledProperties() {
        AgentProperties properties = new AgentProperties();
        properties.setEnabled(true);
        properties.setMaxConcurrency(2);
        properties.setMaxRetrievalSteps(3);
        return properties;
    }

    private static ToolRegistry noopTools() {
        return (invocation, budget) -> {
            throw new AssertionError("unexpected tool call");
        };
    }

    private static DefaultPlanExecutor.Finisher okFinisher() {
        return (exec, budget) -> {
            List<AgentTrace.Item> items = exec.plan().items().stream()
                    .map(item -> {
                        if (exec.failures().containsKey(item.itemId())) {
                            return new AgentTrace.Item(item.itemId(), AgentTrace.ItemStatus.FAILED, List.of());
                        }
                        boolean covered = !exec.evidence().coverage().getOrDefault(item.itemId(), List.of()).isEmpty();
                        return new AgentTrace.Item(item.itemId(),
                                covered ? AgentTrace.ItemStatus.ANSWERED : AgentTrace.ItemStatus.INSUFFICIENT,
                                List.of());
                    })
                    .toList();
            AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT,
                    items.stream().anyMatch(i -> i.status() == AgentTrace.ItemStatus.FAILED),
                    List.of(new AgentTrace.Step(AgentTrace.StepType.GENERATE, null, null, null, 1)),
                    items, List.of());
            return new AgentOutcome(exec.plan(),
                    items.stream().map(i -> new AgentOutcome.ItemResult(i, null, exec.tools().get(i.itemId()))).toList(),
                    null, trace, null, null);
        };
    }

    private static QaAskPreparation preparation(String redactedQuestion) {
        return new QaAskPreparation(1L, "01K00000000000000000000000", null,
                2L, 3L, 4L, "01K10000000000000000000000", 5L, 6L,
                "template", redactedQuestion, QaAskPreparation.Disposition.NEW, null);
    }

    private static RagRetrievalHit hit(long chunkRefId, long versionId, double score, String quote) {
        return new RagRetrievalHit(chunkRefId, versionId, score, "劳动合同法", "法律",
                "第一章", "第八十二条", "https://example.invalid/law", quote, 1,
                LocalDate.of(2008, 1, 1), null);
    }
}
