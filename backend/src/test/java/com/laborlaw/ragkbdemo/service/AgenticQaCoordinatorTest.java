package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.agent.tool.DefaultToolRegistry;
import com.laborlaw.ragkbdemo.agent.verify.AnswerAssembler;
import com.laborlaw.ragkbdemo.agent.verify.DefaultItemVerifier;
import com.laborlaw.ragkbdemo.agent.verify.ItemResponseParser;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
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
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.LegalRetrievalService;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;
import com.laborlaw.ragkbdemo.rag.retrieval.RetrievalCandidateGateway;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgenticQaCoordinatorTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String ANSWER_ID = "01K10000000000000000000000";
    private static final String PARENT_ANSWER_ID = "01K20000000000000000000000";
    private static final LocalDate AS_OF = LocalDate.of(2026, 12, 26);

    private AgentProperties agentProperties;
    private QaAskProperties qaProperties;
    private RetrievalProperties retrievalProperties;
    private LegalRetrievalService retrievalService;
    private ChatGenerationGateway chatGateway;
    private QaSessionMapper sessionMapper;
    private QaAnswerMapper answerMapper;
    private QaMessageMapper messageMapper;
    private AgentTraceCodec traceCodec;
    private ContinuationVerifier continuationVerifier;
    private AgenticQaCoordinator coordinator;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        agentProperties = new AgentProperties();
        agentProperties.setEnabled(true);
        agentProperties.setTotalBudget(Duration.ofSeconds(60));
        qaProperties = new QaAskProperties();
        retrievalProperties = new RetrievalProperties();
        retrievalService = mock(LegalRetrievalService.class);
        chatGateway = mock(ChatGenerationGateway.class);
        sessionMapper = mock(QaSessionMapper.class);
        answerMapper = mock(QaAnswerMapper.class);
        messageMapper = mock(QaMessageMapper.class);
        traceCodec = new AgentTraceCodec(objectMapper);
        continuationVerifier = new ContinuationVerifier(answerMapper, traceCodec);
        coordinator = new AgenticQaCoordinator(
                agentProperties,
                qaProperties,
                retrievalProperties,
                new QaQuestionPolicy(),
                retrievalService,
                new EvidenceContextFactory(qaProperties),
                chatGateway,
                new DefaultToolRegistry(),
                new ItemResponseParser(objectMapper),
                new DefaultItemVerifier(),
                new AnswerAssembler(new EvidenceContextFactory(qaProperties)),
                sessionMapper,
                answerMapper,
                messageMapper,
                continuationVerifier
        );
    }

    @Test
    void disabledFlagRoutesFastPathWithoutTouchingSessionOrExternalServices() {
        agentProperties.setEnabled(false);
        QaAskPreparation prep = preparation("未签书面合同怎么算？另外2026年杭州市区最低工资是多少？", true, null);

        var decision = coordinator.decide(prep, coordinator.startBudget());

        assertThat(decision.route()).isEqualTo(AgentTrace.Route.FAST_PATH);
        assertThat(decision.verifiedContinuation()).isNull();
        verifyNoInteractions(sessionMapper, answerMapper, messageMapper, retrievalService, chatGateway);
    }

    @Test
    void compoundPartialAnswerCompletedForTraceClientsAndDowngradedForLegacyClients() {
        String question = "未签书面劳动合同的二倍工资责任怎么规定？另外公司不缴社保怎么补缴？";
        RagRetrievalHit hit1 = hit(82L, 1L, "中华人民共和国劳动合同法", "第八十二条",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。");
        RagRetrievalHit hit2 = hit(10L, 1L, "中华人民共和国社会保险法", "第八十六条",
                "用人单位未按时足额缴纳社会保险费的，由社会保险费征收机构责令限期缴纳或者补足。");

        when(retrievalService.retrieve(any(RagRetrievalRequest.class), any(RequestBudget.class)))
                .thenAnswer(inv -> {
                    RagRetrievalRequest req = inv.getArgument(0);
                    return req.question().contains("二倍工资")
                            ? RagRetrievalResult.success(List.of(hit1))
                            : RagRetrievalResult.success(List.of(hit2));
                });
        when(chatGateway.generate(any(ChatGenerationRequest.class), any(RequestBudget.class)))
                .thenAnswer(inv -> {
                    ChatGenerationRequest req = inv.getArgument(0);
                    if (req.question().contains("item_id: i1")) {
                        return new ChatGenerationResponse("""
                                {"item_id":"i1","status":"ANSWERED",
                                 "conclusionSummary":"超过一个月不满一年未签书面合同应每月支付二倍工资。",
                                 "claims":[{"claimNo":1,"claimType":"CONCLUSION","claimText":"用人单位应每月支付二倍工资。","citationNos":[1]}],
                                 "actionSteps":["收集入职和发薪记录"],"evidenceChecklist":["工资条"],"cautions":[]}
                                """, "glm-4.7", "stop", 10, 20);
                    }
                    return new ChatGenerationResponse("""
                            {"item_id":"i2","status":"INSUFFICIENT",
                             "conclusionSummary":"现有依据未覆盖2026年杭州市区最低工资标准。",
                             "claims":[],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                            """, "glm-4.7", "stop", 8, 12);
                });

        // Trace-capable client: partial COMPLETED
        QaAskPreparation tracePrep = preparation(question, true, null);
        RequestBudget budget1 = coordinator.startBudget();
        var decision1 = coordinator.decide(tracePrep, budget1);
        assertThat(decision1.route()).isEqualTo(AgentTrace.Route.AGENT);

        var res1 = coordinator.execute(command(question, true, null), tracePrep, decision1, budget1);
        assertThat(res1.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(res1.agentTrace()).isNotNull();
        assertThat(res1.agentTrace().route()).isEqualTo(AgentTrace.Route.AGENT);
        assertThat(res1.agentTrace().partial()).isTrue();
        assertThat(res1.agentTrace().items()).hasSize(2);
        assertThat(res1.agentTrace().items().get(0).status()).isEqualTo(AgentTrace.ItemStatus.ANSWERED);
        assertThat(res1.agentTrace().items().get(0).citationNos()).containsExactly(1);
        assertThat(res1.agentTrace().items().get(1).status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(res1.agentTrace().items().get(1).citationNos()).isEmpty();
        assertThat(res1.agentTrace().steps()).extracting(AgentTrace.Step::type)
                .contains(AgentTrace.StepType.ROUTE, AgentTrace.StepType.PLAN,
                        AgentTrace.StepType.RETRIEVE, AgentTrace.StepType.GENERATE, AgentTrace.StepType.VERIFY);

        // Legacy client (supportsAgentTrace=false): strictly downgraded to INSUFFICIENT with no citations
        QaAskPreparation legacyPrep = preparation(question, false, null);
        RequestBudget budget2 = coordinator.startBudget();
        var decision2 = coordinator.decide(legacyPrep, budget2);
        var res2 = coordinator.execute(command(question, false, null), legacyPrep, decision2, budget2);
        assertThat(res2.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(res2.completion()).isNull();
        assertThat(res2.agentTrace()).isNull();
    }

    @Test
    void calculationWithoutParamsReturnsMissingParamsAndSkipsChat() {
        String question = "入职未签书面劳动合同，请帮我核算二倍工资差额是多少？";
        RagRetrievalHit hit = hit(82L, 1L, "中华人民共和国劳动合同法", "第八十二条",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。");
        when(retrievalService.retrieve(any(RagRetrievalRequest.class), any(RequestBudget.class)))
                .thenReturn(RagRetrievalResult.success(List.of(hit)));

        QaAskPreparation prep = preparation(question, true, null);
        RequestBudget budget = coordinator.startBudget();
        var decision = coordinator.decide(prep, budget);
        var result = coordinator.execute(command(question, true, null), prep, decision, budget);

        assertThat(result.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(result.agentTrace()).isNotNull();
        assertThat(result.agentTrace().items())
                .containsExactly(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of()));
        assertThat(result.agentTrace().missingParams())
                .extracting(MissingParam::key)
                .containsExactly(MissingParam.Key.MONTHLY_WAGE, MissingParam.Key.UNPAID_MONTHS);
        verifyNoInteractions(chatGateway);
    }

    @Test
    void verifiedContinuationRunsToolAndKeepsSensitiveValuesOutOfAgentTrace() throws Exception {
        QaSession session = activeSession();
        QaAnswer parentAnswer = parentAwaitingDoubleWageParams();
        QaMessage parentQuestion = new QaMessage();
        parentQuestion.setId(99L);
        parentQuestion.setContentRedacted("入职未签书面劳动合同，请帮我核算二倍工资差额是多少？");

        when(sessionMapper.selectById(1L)).thenReturn(session);
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 1L)).thenReturn(parentAnswer);
        when(messageMapper.selectById(99L)).thenReturn(parentQuestion);

        RagRetrievalHit hit = hit(82L, 1L, "中华人民共和国劳动合同法", "第八十二条",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。");
        when(retrievalService.retrieve(any(RagRetrievalRequest.class), any(RequestBudget.class)))
                .thenReturn(RagRetrievalResult.success(List.of(hit)));
        when(chatGateway.generate(any(ChatGenerationRequest.class), any(RequestBudget.class)))
                .thenReturn(new ChatGenerationResponse("""
                        {"item_id":"i1","status":"ANSWERED",
                         "conclusionSummary":"依据劳动合同法第八十二条，用人单位应当支付二倍工资差额。",
                         "claims":[{"claimNo":1,"claimType":"CONCLUSION","claimText":"符合二倍工资差额支付条件。","citationNos":[1]}],
                         "actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                        """, "glm-4.7", "stop", 12, 18));

        Continuation cont = new Continuation(PARENT_ANSWER_ID, "i1", Map.of(
                MissingParam.Key.MONTHLY_WAGE, "6000.25",
                MissingParam.Key.UNPAID_MONTHS, "3"
        ));
        QaAskPreparation prep = preparation("请按补充的信息重新计算。", true, cont);
        RequestBudget budget = coordinator.startBudget();
        var decision = coordinator.decide(prep, budget);
        assertThat(decision.route()).isEqualTo(AgentTrace.Route.AGENT);
        assertThat(decision.verifiedContinuation()).isNotNull();

        var result = coordinator.execute(command("请按补充的信息重新计算。", true, cont), prep, decision, budget);

        assertThat(result.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(result.completion().answer().conclusionSummary()).contains("18000.75元");
        assertThat(result.completion().answer().conclusionSummary()).contains("3个月");

        // Ensure prompt sent to LLM never contained raw user wage or server-computed amount
        ArgumentCaptor<ChatGenerationRequest> promptCap = ArgumentCaptor.forClass(ChatGenerationRequest.class);
        verify(chatGateway).generate(promptCap.capture(), any(RequestBudget.class));
        assertThat(promptCap.getValue().question()).doesNotContain("6000.25", "18000.75");

        // Ensure persisted agent_trace JSON never contains raw params or numeric tool results
        String traceJson = traceCodec.encode(result.agentTrace());
        assertThat(traceJson).doesNotContain("6000.25", "18000.75", "\"params\":", "continuation");
        assertThat(result.agentTrace().steps()).extracting(AgentTrace.Step::type)
                .contains(AgentTrace.StepType.TOOL);
    }

    @Test
    void invalidOrCrossSessionContinuationIsRejectedBeforeRetrievalAndChat() {
        QaSession session = activeSession();
        when(sessionMapper.selectById(1L)).thenReturn(session);
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 1L)).thenReturn(null);

        Continuation cont = new Continuation(PARENT_ANSWER_ID, "i1", Map.of(MissingParam.Key.MONTHLY_WAGE, "5000"));
        QaAskPreparation prep = preparation("请按补充的信息重新计算。", true, cont);

        ApiOperationException ex = catchThrowableOfType(
                () -> coordinator.decide(prep, coordinator.startBudget()),
                ApiOperationException.class);
        assertThat(ex.getStatusCode()).isEqualTo(403);
        verifyNoInteractions(retrievalService, chatGateway);
    }

    @Test
    void chatDependencyFailurePreservesFailedDiagnostic() {
        String question = "未签书面劳动合同的二倍工资责任是什么？另外社保怎么补缴？";
        RagRetrievalHit hit = hit(82L, 1L, "中华人民共和国劳动合同法", "第八十二条",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。");
        when(retrievalService.retrieve(any(RagRetrievalRequest.class), any(RequestBudget.class)))
                .thenReturn(RagRetrievalResult.success(List.of(hit)));
        when(chatGateway.generate(any(ChatGenerationRequest.class), any(RequestBudget.class)))
                .thenThrow(new ChatGenerationException("CHAT_UNAVAILABLE", "provider error secret"));

        QaAskPreparation prep = preparation(question, true, null);
        RequestBudget budget = coordinator.startBudget();
        var decision = coordinator.decide(prep, budget);
        var result = coordinator.execute(command(question, true, null), prep, decision, budget);

        assertThat(result.status()).isEqualTo(QaAnswerStatus.FAILED);
        assertThat(result.diagnostic()).isEqualTo(QaAskDiagnostic.CHAT_UNAVAILABLE);
        assertThat(result.completion()).isNull();
    }

    @Test
    void legalRetrievalServiceChecksBudgetAndDelegatesEmbedding() {
        EmbeddingGateway embedding = mock(EmbeddingGateway.class);
        RetrievalCandidateGateway candidates = mock(RetrievalCandidateGateway.class);
        RequestBudget budget = RequestBudget.start(Duration.ofSeconds(10));
        when(embedding.embed("测试问题", budget)).thenReturn(List.of(0.5, 0.5));
        when(embedding.expectedDimension()).thenReturn(2);
        when(candidates.search(any(), any(), any(RequestBudget.class))).thenReturn(List.of());
        when(candidates.search(any(), any())).thenReturn(List.of());

        LegalRetrievalService realService = new LegalRetrievalService(embedding, candidates, new RetrievalProperties());
        realService.retrieve(new RagRetrievalRequest("测试问题", 5, 0.55, "CN", AS_OF), budget);
        verify(embedding, times(1)).embed("测试问题", budget);
        verify(embedding, never()).embed("测试问题");
        verify(candidates, times(1)).search(any(), any(), eq(budget));
    }

    private QaSession activeSession() {
        QaSession session = new QaSession();
        session.setId(1L);
        session.setPublicId(SESSION_ID);
        session.setStatus("ACTIVE");
        session.setExpiresAt(LocalDateTime.now().plusDays(1));
        return session;
    }

    private QaAnswer parentAwaitingDoubleWageParams() {
        QaAnswer parent = new QaAnswer();
        parent.setId(50L);
        parent.setPublicId(PARENT_ANSWER_ID);
        parent.setQuestionMessageId(99L);
        parent.setAnswerStatus(QaAnswerStatus.INSUFFICIENT.name());
        AgentTrace trace = new AgentTrace(
                AgentTrace.Route.AGENT,
                false,
                List.of(new AgentTrace.Step(AgentTrace.StepType.TOOL, "i1",
                        ToolRegistry.Tool.CALC_DOUBLE_WAGE, null, 1L)),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.MONTHLY_WAGE, true),
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)
                )
        );
        parent.setAgentTrace(traceCodec.encode(trace));
        return parent;
    }

    private QaAskPreparation preparation(String redactedQuestion, boolean supportsAgentTrace, Continuation cont) {
        return new QaAskPreparation(
                1L, SESSION_ID, null, 2L, 3L, 4L, ANSWER_ID, 5L, 6L,
                "prompt", redactedQuestion, QaAskPreparation.Disposition.NEW, null,
                supportsAgentTrace, cont);
    }

    private QaAskCommand command(String question, boolean supportsAgentTrace, Continuation cont) {
        return new QaAskCommand(
                cont == null ? null : SESSION_ID,
                "req-1",
                question,
                "CN",
                AS_OF,
                "raw-token",
                supportsAgentTrace,
                cont);
    }

    private RagRetrievalHit hit(long chunkId, long docVersionId, String title, String articleNo, String quote) {
        return new RagRetrievalHit(chunkId, docVersionId, 0.92, title, "法律", "章", articleNo,
                "https://example.org/" + chunkId, quote, 1, null, null);
    }
}
