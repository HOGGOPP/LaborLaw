package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.agent.plan.BoundedPlanner;
import com.laborlaw.ragkbdemo.agent.plan.DefaultAgentRouter;
import com.laborlaw.ragkbdemo.agent.plan.DefaultPlanExecutor;
import com.laborlaw.ragkbdemo.agent.plan.EvidenceMerger;
import com.laborlaw.ragkbdemo.agent.plan.PlanValidator;
import com.laborlaw.ragkbdemo.agent.plan.StepBudget;
import com.laborlaw.ragkbdemo.agent.verify.AnswerAssembler;
import com.laborlaw.ragkbdemo.agent.verify.DeadlineAnswer;
import com.laborlaw.ragkbdemo.agent.verify.DefaultItemVerifier;
import com.laborlaw.ragkbdemo.agent.verify.ItemPrompt;
import com.laborlaw.ragkbdemo.agent.verify.ItemResponseParser;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationException;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationGateway;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationRequest;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.LegalRetrievalService;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Orchestrates the opt-in Milestone 1 Agentic QA path using a single shared RequestBudget.
 * Never logs raw questions, continuation params, tool outputs, or provider diagnostics.
 */
@Service
public class AgenticQaCoordinator {
    private static final Duration DEFAULT_STEP_LIMIT = Duration.ofSeconds(60);

    private final AgentProperties agentProperties;
    private final QaAskProperties qaProperties;
    private final QaQuestionPolicy policy;
    private final LegalRetrievalService retrievalService;
    private final EvidenceContextFactory evidenceContextFactory;
    private final ChatGenerationGateway chatGateway;
    private final ToolRegistry toolRegistry;
    private final ItemResponseParser itemResponseParser;
    private final DefaultItemVerifier itemVerifier;
    private final AnswerAssembler answerAssembler;
    private final QaSessionMapper sessionMapper;
    private final QaAnswerMapper answerMapper;
    private final QaMessageMapper messageMapper;
    private final ContinuationVerifier continuationVerifier;
    private final DefaultAgentRouter router;
    private final PlanValidator planValidator;
    private final BoundedPlanner planner;
    private final EvidenceMerger evidenceMerger;

    @Autowired
    public AgenticQaCoordinator(
            AgentProperties agentProperties,
            QaAskProperties qaProperties,
            RetrievalProperties retrievalProperties,
            QaQuestionPolicy policy,
            LegalRetrievalService retrievalService,
            EvidenceContextFactory evidenceContextFactory,
            ChatGenerationGateway chatGateway,
            ToolRegistry toolRegistry,
            ItemResponseParser itemResponseParser,
            DefaultItemVerifier itemVerifier,
            AnswerAssembler answerAssembler,
            QaSessionMapper sessionMapper,
            QaAnswerMapper answerMapper,
            QaMessageMapper messageMapper,
            ContinuationVerifier continuationVerifier) {
        this.agentProperties = Objects.requireNonNull(agentProperties, "agentProperties");
        this.qaProperties = Objects.requireNonNull(qaProperties, "qaProperties");
        Objects.requireNonNull(retrievalProperties, "retrievalProperties");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.retrievalService = Objects.requireNonNull(retrievalService, "retrievalService");
        this.evidenceContextFactory = Objects.requireNonNull(evidenceContextFactory, "evidenceContextFactory");
        this.chatGateway = Objects.requireNonNull(chatGateway, "chatGateway");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.itemResponseParser = Objects.requireNonNull(itemResponseParser, "itemResponseParser");
        this.itemVerifier = Objects.requireNonNull(itemVerifier, "itemVerifier");
        this.answerAssembler = Objects.requireNonNull(answerAssembler, "answerAssembler");
        this.sessionMapper = Objects.requireNonNull(sessionMapper, "sessionMapper");
        this.answerMapper = Objects.requireNonNull(answerMapper, "answerMapper");
        this.messageMapper = Objects.requireNonNull(messageMapper, "messageMapper");
        this.continuationVerifier = Objects.requireNonNull(continuationVerifier, "continuationVerifier");
        this.router = new DefaultAgentRouter(agentProperties);
        this.planValidator = new PlanValidator(agentProperties, policy);
        this.planner = new BoundedPlanner(planValidator);
        this.evidenceMerger = new EvidenceMerger(qaProperties, retrievalProperties);
    }

    public boolean isEnabled() {
        return agentProperties.isEnabled();
    }

    public RequestBudget startBudget() {
        return RequestBudget.start(agentProperties.getTotalBudget());
    }

    public RouteDecision decide(QaAskPreparation preparation, RequestBudget budget) {
        long routeStarted = System.nanoTime();
        if (!agentProperties.isEnabled()) {
            return new RouteDecision(AgentTrace.Route.FAST_PATH, null, elapsedMillis(routeStarted));
        }
        ContinuationVerifier.VerifiedContinuation verified = null;
        Continuation authorized = null;
        if (preparation.continuation() != null) {
            QaSession session = sessionMapper.selectById(preparation.sessionInternalId());
            verified = continuationVerifier.verify(session, preparation.continuation());
            authorized = preparation.continuation();
        }
        AgentTrace.Route route = router.route(preparation.redactedQuestion(), budget, authorized);
        return new RouteDecision(route, verified, elapsedMillis(routeStarted));
    }

    /** Executes the Agentic Plan-and-Execute pipeline and returns an internal outcome for terminal persistence. */
    public ExecutionResult execute(
            QaAskCommand command,
            QaAskPreparation preparation,
            RouteDecision decision,
            RequestBudget budget) {
        List<AgentTrace.Step> prefixSteps = new ArrayList<>();
        prefixSteps.add(new AgentTrace.Step(AgentTrace.StepType.ROUTE, null, null, null, decision.routeElapsedMs()));

        BoundedPlanner.Planning planning;
        try {
            planning = buildPlan(preparation, decision.verifiedContinuation(), budget);
        } catch (PlanValidator.Refused refused) {
            return ExecutionResult.refused();
        }
        prefixSteps.addAll(planning.steps());

        Duration stepLimit = effectiveStepLimit(agentProperties.getTotalBudget());
        ContinuationVerifier.VerifiedContinuation verified = decision.verifiedContinuation();
        DefaultPlanExecutor executor = new DefaultPlanExecutor(
                agentProperties,
                qaProperties,
                planValidator,
                stepLimit,
                (request, stepBudget) -> retrieveWithStepBudget(request, stepBudget),
                evidenceMerger,
                toolRegistry,
                (item, prep) -> resolveAuthorizedParams(item, verified),
                (execution, reqBudget) -> finishExecution(execution, reqBudget, planning.reason())
        );

        AgentOutcome outcome;
        try {
            outcome = executor.execute(planning.plan(), preparation, command.jurisdictionCode(),
                    command.asOfDate(), budget);
        } catch (PlanValidator.Refused refused) {
            return ExecutionResult.refused();
        }

        List<AgentTrace.Step> combinedSteps = new ArrayList<>(prefixSteps.size() + outcome.agentTrace().steps().size());
        combinedSteps.addAll(prefixSteps);
        combinedSteps.addAll(outcome.agentTrace().steps());
        AgentTrace rawTrace = outcome.agentTrace();
        AgentTrace combinedTrace = new AgentTrace(
                AgentTrace.Route.AGENT, rawTrace.partial(), combinedSteps,
                rawTrace.items(), rawTrace.missingParams());
        AgentTrace publicTrace = preparation.supportsAgentTrace() ? combinedTrace : null;

        if (outcome.diagnostic() != null) {
            return ExecutionResult.failed(outcome.diagnostic());
        }
        if (allRefused(rawTrace.items())) {
            return ExecutionResult.refused();
        }
        if (outcome.completion() == null) {
            return ExecutionResult.insufficient(publicTrace);
        }
        if (!preparation.supportsAgentTrace() && combinedTrace.partial()) {
            return ExecutionResult.insufficient(null);
        }
        return ExecutionResult.completed(outcome.completion(), publicTrace);
    }

    private BoundedPlanner.Planning buildPlan(
            QaAskPreparation preparation,
            ContinuationVerifier.VerifiedContinuation verified,
            RequestBudget budget) {
        if (verified != null) {
            return buildContinuationPlan(preparation, verified, budget);
        }
        try {
            return planner.planWithTrace(preparation.redactedQuestion(), budget);
        } catch (PlanValidator.Refused refused) {
            throw refused;
        } catch (RuntimeException invalid) {
            long start = System.nanoTime();
            AgentPlan fallback = planValidator.validate(new AgentPlan(List.of(
                    new AgentPlan.Item("i1", preparation.redactedQuestion(), List.of(), null))));
            List<AgentTrace.Step> steps = List.of(
                    new AgentTrace.Step(AgentTrace.StepType.PLAN, null, null, null, elapsedMillis(start)),
                    new AgentTrace.Step(AgentTrace.StepType.FALLBACK, null, null, null, 0));
            return new BoundedPlanner.Planning(fallback, AgentOutcome.FallbackReason.PLAN_INVALID, steps);
        }
    }

    private BoundedPlanner.Planning buildContinuationPlan(
            QaAskPreparation preparation,
            ContinuationVerifier.VerifiedContinuation verified,
            RequestBudget budget) {
        long start = System.nanoTime();
        String parentQuestion = loadParentRedactedQuestion(preparation.sessionInternalId(), verified);
        if (parentQuestion != null && policy.evaluate(parentQuestion) == QaQuestionPolicy.Decision.REFUSE) {
            throw new PlanValidator.Refused();
        }
        String effectiveQuestion = parentQuestion == null ? preparation.redactedQuestion() : parentQuestion;
        AgentPlan parentPlan = null;
        try {
            parentPlan = planner.plan(effectiveQuestion, budget);
        } catch (PlanValidator.Refused refused) {
            throw refused;
        } catch (RuntimeException ignored) {
            parentPlan = null;
        }

        AgentPlan.Item matchedItem = null;
        if (parentPlan != null) {
            for (AgentPlan.Item candidate : parentPlan.items()) {
                if (verified.itemId().equals(candidate.itemId())) {
                    matchedItem = candidate;
                    break;
                }
            }
        }

        ToolRegistry.Rule rule = resolveContinuationRule(matchedItem, verified, effectiveQuestion);
        if (rule == null || rule.tool() != verified.tool()) {
            throw new ApiOperationException(400, "Continuation is not allowed");
        }
        String itemQuestion = matchedItem != null ? matchedItem.redactedQuestion() : effectiveQuestion;
        if (policy.evaluate(itemQuestion) == QaQuestionPolicy.Decision.REFUSE) {
            throw new PlanValidator.Refused();
        }
        AgentPlan single = planValidator.validate(new AgentPlan(List.of(
                new AgentPlan.Item(verified.itemId(), itemQuestion, List.of(), rule))));
        AgentTrace.Step step = new AgentTrace.Step(AgentTrace.StepType.PLAN, verified.itemId(),
                null, null, elapsedMillis(start));
        return new BoundedPlanner.Planning(single, null, List.of(step));
    }

    private String loadParentRedactedQuestion(
            long sessionInternalId,
            ContinuationVerifier.VerifiedContinuation verified) {
        QaAnswer parent = answerMapper.selectByPublicIdAndSessionId(
                verified.parentAnswerId(), sessionInternalId);
        if (parent == null || parent.getQuestionMessageId() == null) {
            return null;
        }
        QaMessage message = messageMapper.selectById(parent.getQuestionMessageId());
        if (message == null || message.getContentRedacted() == null || message.getContentRedacted().isBlank()) {
            return null;
        }
        return message.getContentRedacted();
    }

    private ToolRegistry.Rule resolveContinuationRule(
            AgentPlan.Item matchedItem,
            ContinuationVerifier.VerifiedContinuation verified,
            String question) {
        if (matchedItem != null && matchedItem.toolRule() != null
                && matchedItem.toolRule().tool() == verified.tool()) {
            return matchedItem.toolRule();
        }
        return switch (verified.tool()) {
            case CALC_DOUBLE_WAGE -> ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS;
            case CALC_SEVERANCE -> {
                if (question.matches("(?i).*N\\s*\\+\\s*1.*")) yield ToolRegistry.Rule.N_PLUS_ONE;
                if (question.matches("(?i).*(?:违法解除|违法辞退|赔偿金|2N).*")) yield ToolRegistry.Rule.ART_87_2N;
                yield ToolRegistry.Rule.ART_47_N;
            }
            case CALC_DEADLINE -> {
                if (question.contains("仲裁")) yield ToolRegistry.Rule.LABOR_ARBITRATION_ONE_YEAR;
                String applicant = verified.params().get(MissingParam.Key.APPLICANT);
                if ("EMPLOYER".equals(applicant)) yield ToolRegistry.Rule.INJURY_EMPLOYER_30_DAYS;
                if ("INDIVIDUAL".equals(applicant)) yield ToolRegistry.Rule.INJURY_INDIVIDUAL_ONE_YEAR;
                yield null;
            }
        };
    }

    private Map<MissingParam.Key, String> resolveAuthorizedParams(
            AgentPlan.Item item,
            ContinuationVerifier.VerifiedContinuation verified) {
        if (verified == null || item.toolRule() == null) {
            return Map.of();
        }
        if (!verified.itemId().equals(item.itemId()) || verified.tool() != item.toolRule().tool()) {
            return Map.of();
        }
        return verified.params();
    }

    private RagRetrievalResult retrieveWithStepBudget(RagRetrievalRequest request, StepBudget stepBudget)
            throws Exception {
        Duration remaining = stepBudget.remaining();
        if (remaining.isZero() || remaining.isNegative() || stepBudget.remainingMillis() == 0) {
            throw new TimeoutException("step budget exhausted");
        }
        return retrievalService.retrieve(request, RequestBudget.start(remaining));
    }

    private AgentOutcome finishExecution(
            DefaultPlanExecutor.Execution execution,
            RequestBudget budget,
            AgentOutcome.FallbackReason planningFallback) {
        List<AgentTrace.Step> steps = new ArrayList<>();
        List<AgentOutcome.ItemResult> itemResults = new ArrayList<>();
        QaAskPreparation preparation = execution.preparation();
        QaAskDiagnostic firstCoreFailure = null;
        String modelName = "DETERMINISTIC";
        String finishReason = null;
        int totalInputTokens = 0;
        int totalOutputTokens = 0;
        Instant started = Instant.now();

        for (AgentPlan.Item item : execution.plan().items()) {
            String itemId = item.itemId();
            QaAskDiagnostic retrievalFailure = execution.failures().get(itemId);
            if (retrievalFailure != null) {
                if (firstCoreFailure == null) firstCoreFailure = retrievalFailure;
                itemResults.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, AgentTrace.ItemStatus.FAILED, List.of()), null, null));
                continue;
            }

            ToolRegistry.ToolResult toolResult = execution.tools().get(itemId);
            if (item.toolRule() != null && toolResult != null
                    && toolResult.rule() == item.toolRule()
                    && (toolResult.status() == ToolRegistry.Status.MISSING_PARAMS
                    || (toolResult.status() == ToolRegistry.Status.INVALID_PARAMS
                    && !toolResult.missingParams().isEmpty()))) {
                itemResults.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, AgentTrace.ItemStatus.MISSING_PARAMS, List.of()),
                        null, toolResult));
                steps.add(new AgentTrace.Step(AgentTrace.StepType.VERIFY, itemId, null, null, 0));
                continue;
            }

            List<RagRetrievalHit> coveredHits = execution.evidence().coverage().getOrDefault(itemId, List.of());
            if (coveredHits.isEmpty()) {
                itemResults.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, AgentTrace.ItemStatus.INSUFFICIENT, List.of()),
                        null, toolResult));
                continue;
            }

            EvidenceContext itemEvidence;
            try {
                itemEvidence = evidenceContextFactory.createUnique(coveredHits);
            } catch (IllegalArgumentException ex) {
                if (firstCoreFailure == null) firstCoreFailure = QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE;
                itemResults.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, AgentTrace.ItemStatus.FAILED, List.of()), null, null));
                continue;
            }
            if (itemEvidence.blocks().isEmpty()) {
                itemResults.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, AgentTrace.ItemStatus.INSUFFICIENT, List.of()),
                        null, toolResult));
                continue;
            }

            if (budget.remainingMillis() == 0) {
                AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                        itemResults.stream().map(AgentOutcome.ItemResult::item).toList(), List.of());
                return new AgentOutcome(execution.plan(), itemResults, null, trace,
                        QaAskDiagnostic.CHAT_TIMEOUT, AgentOutcome.FallbackReason.BUDGET_EXHAUSTED);
            }

            // Bind the statutory period to frozen evidence before the assembler adds the deadline.
            if (toolResult != null && toolResult.status() == ToolRegistry.Status.CALCULATED
                    && toolResult.rule().tool() == ToolRegistry.Tool.CALC_DEADLINE) {
                long verifyStarted = System.nanoTime();
                var candidate = DeadlineAnswer.candidate(toolResult.rule(), itemEvidence);
                itemResults.add(itemVerifier.verify(item, itemEvidence, candidate, toolResult, budget));
                steps.add(new AgentTrace.Step(AgentTrace.StepType.VERIFY, itemId, null, null,
                        elapsedMillis(verifyStarted)));
                continue;
            }

            long genStarted = System.nanoTime();
            ChatGenerationResponse generated;
            try {
                generated = chatGateway.generate(new ChatGenerationRequest(
                        ItemPrompt.systemInstructions(),
                        ItemPrompt.userPrompt(item, itemEvidence, toolResult),
                        itemEvidence.blocks().stream().map(EvidenceContext.Block::renderedText).toList(),
                        itemResponseParser.responseSchema(),
                        preparation.answerId() + "-" + itemId
                ), budget);
                steps.add(new AgentTrace.Step(AgentTrace.StepType.GENERATE, itemId, null, null,
                        elapsedMillis(genStarted)));
            } catch (ChatGenerationException ex) {
                steps.add(new AgentTrace.Step(AgentTrace.StepType.GENERATE, itemId, null, null,
                        elapsedMillis(genStarted)));
                QaAskDiagnostic diagnostic = chatDiagnostic(ex.getDiagnosticCode());
                if (firstCoreFailure == null) firstCoreFailure = diagnostic;
                AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                        List.of(new AgentTrace.Item(itemId, AgentTrace.ItemStatus.FAILED, List.of())), List.of());
                return new AgentOutcome(execution.plan(), itemResults, null, trace, diagnostic, planningFallback);
            }

            modelName = generated.modelName();
            finishReason = generated.finishReason();
            totalInputTokens += Math.max(0, generated.inputTokens());
            totalOutputTokens += Math.max(0, generated.outputTokens());

            long verifyStarted = System.nanoTime();
            ItemResponseParser.ParsedItemResponse parsed;
            try {
                parsed = itemResponseParser.parse(generated.rawText(), item, itemEvidence);
            } catch (IllegalArgumentException ex) {
                steps.add(new AgentTrace.Step(AgentTrace.StepType.VERIFY, itemId, null, null,
                        elapsedMillis(verifyStarted)));
                AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                        List.of(new AgentTrace.Item(itemId, AgentTrace.ItemStatus.FAILED, List.of())), List.of());
                return new AgentOutcome(execution.plan(), itemResults, null, trace,
                        QaAskDiagnostic.ANSWER_STRUCTURE_INVALID, planningFallback);
            }

            AgentOutcome.ItemResult verifiedResult = itemVerifier.verifyParsed(
                    item, itemEvidence, parsed, toolResult, budget);
            steps.add(new AgentTrace.Step(AgentTrace.StepType.VERIFY, itemId, null, null,
                    elapsedMillis(verifyStarted)));
            itemResults.add(verifiedResult);
        }

        boolean hasAnswered = itemResults.stream()
                .anyMatch(r -> r.item().status() == AgentTrace.ItemStatus.ANSWERED);
        if (!hasAnswered && firstCoreFailure != null) {
            AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                    itemResults.stream().map(AgentOutcome.ItemResult::item).toList(), List.of());
            return new AgentOutcome(execution.plan(), itemResults, null, trace,
                    firstCoreFailure, planningFallback);
        }

        AnswerAssembler.AssembledAnswer assembled = answerAssembler.assemble(
                AgentTrace.Route.AGENT, steps, itemResults, preparation.supportsAgentTrace());
        AgentTrace trace = assembled.agentTrace() != null
                ? assembled.agentTrace()
                : new AgentTrace(AgentTrace.Route.AGENT, false, steps,
                itemResults.stream().map(AgentOutcome.ItemResult::item).toList(), List.of());

        if (assembled.status() == QaAnswerStatus.COMPLETED) {
            ChatGenerationResponse aggregate = new ChatGenerationResponse(
                    "{}",
                    Objects.requireNonNullElse(modelName, "UNKNOWN"),
                    finishReason == null ? "stop" : finishReason,
                    totalInputTokens,
                    totalOutputTokens);
            AgentOutcome.Completion completion = answerAssembler.toCompletion(
                    assembled, aggregate, Duration.between(started, Instant.now()));
            return new AgentOutcome(execution.plan(), itemResults, completion, trace, null, planningFallback);
        }

        return new AgentOutcome(execution.plan(), itemResults, null, trace, null, planningFallback);
    }

    private boolean allRefused(List<AgentTrace.Item> items) {
        return !items.isEmpty() && items.stream().allMatch(i -> i.status() == AgentTrace.ItemStatus.REFUSED);
    }

    private Duration effectiveStepLimit(Duration totalBudget) {
        if (totalBudget.compareTo(DEFAULT_STEP_LIMIT) <= 0) {
            return totalBudget;
        }
        return DEFAULT_STEP_LIMIT;
    }

    private QaAskDiagnostic chatDiagnostic(String raw) {
        try {
            return QaAskDiagnostic.valueOf(raw);
        } catch (RuntimeException ignored) {
            return QaAskDiagnostic.CHAT_PROTOCOL_ERROR;
        }
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    public record RouteDecision(
            AgentTrace.Route route,
            ContinuationVerifier.VerifiedContinuation verifiedContinuation,
            long routeElapsedMs) {
    }

    public record ExecutionResult(
            QaAnswerStatus status,
            AgentOutcome.Completion completion,
            AgentTrace agentTrace,
            QaAskDiagnostic diagnostic) {
        static ExecutionResult completed(AgentOutcome.Completion completion, AgentTrace trace) {
            return new ExecutionResult(QaAnswerStatus.COMPLETED, completion, trace, null);
        }

        static ExecutionResult insufficient(AgentTrace trace) {
            return new ExecutionResult(QaAnswerStatus.INSUFFICIENT, null, trace, null);
        }

        static ExecutionResult refused() {
            return new ExecutionResult(QaAnswerStatus.REFUSED, null, null, null);
        }

        static ExecutionResult failed(QaAskDiagnostic diagnostic) {
            return new ExecutionResult(QaAnswerStatus.FAILED, null, null, diagnostic);
        }
    }
}
