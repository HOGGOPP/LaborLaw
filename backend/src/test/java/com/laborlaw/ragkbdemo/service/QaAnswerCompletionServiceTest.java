package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QaAnswerCompletionServiceTest {
    @Mock private QaMessageMapper messageMapper;
    @Mock private QaAnswerMapper answerMapper;
    @Mock private QaAnswerClaimMapper claimMapper;
    @Mock private QaAnswerCitationMapper citationMapper;
    @Mock private AiGenerationRunMapper runMapper;
    @Captor private ArgumentCaptor<QaMessage> messageCaptor;
    @Captor private ArgumentCaptor<QaAnswer> answerCaptor;
    @Captor private ArgumentCaptor<UpdateWrapper<QaAnswer>> answerUpdateCaptor;
    @Captor private ArgumentCaptor<UpdateWrapper<AiGenerationRun>> runUpdateCaptor;
    @Captor private ArgumentCaptor<QaAnswerClaim> claimCaptor;
    @Captor private ArgumentCaptor<QaAnswerCitation> citationCaptor;
    @Captor private ArgumentCaptor<AiGenerationRun> runCaptor;

    private RecordingTransactionManager transactionManager;
    private QaAnswerCompletionService service;

    @BeforeEach
    void setUp() {
        transactionManager = new RecordingTransactionManager();
        service = new QaAnswerCompletionService(new TransactionTemplate(transactionManager), new ObjectMapper(),
                messageMapper, answerMapper, claimMapper, citationMapper, runMapper);
        AtomicLong ids = new AtomicLong(40);
        org.mockito.Mockito.lenient().doAnswer(invocation -> {
            invocation.<QaAnswerClaim>getArgument(0).setId(ids.incrementAndGet());
            return 1;
        }).when(claimMapper).insert(any(QaAnswerClaim.class));
        org.mockito.Mockito.lenient().when(citationMapper.insert(any(QaAnswerCitation.class))).thenReturn(1);
        org.mockito.Mockito.lenient().when(messageMapper.updateById(any(QaMessage.class))).thenReturn(1);
        org.mockito.Mockito.lenient().when(answerMapper.update(isNull(), any())).thenReturn(1);
        org.mockito.Mockito.lenient().when(runMapper.update(isNull(), any())).thenReturn(1);
    }

    @Test
    void completesWithTrustedClaimSnapshotsAndApplicationRenderedAssistantContent() throws Exception {
        RagRetrievalHit first = hit(11L, 21L, 0.91, "first trusted quote");
        RagRetrievalHit second = hit(12L, 22L, 0.81, "second trusted quote");
        EvidenceContext context = context(first, second);
        StructuredLegalAnswer answer = new StructuredLegalAnswer("Supported conclusion", List.of(
                new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "Claim one", List.of(first, first)),
                new StructuredLegalAnswer.Claim(2, StructuredLegalAnswer.ClaimType.LEGAL_BASIS,
                        "Claim two", List.of(first, second))),
                List.of("Do this"), List.of("Check this"), List.of("Take care"), "provider disclaimer");

        var result = service.complete(preparation(), answer, context,
                new ChatGenerationResponse("untrusted raw response", "model-x", "stop", 7, 9), Duration.ofMillis(31));

        verify(messageMapper).updateById(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getContentRedacted())
                .contains("Supported conclusion", "Do this", StructuredLegalAnswer.FIXED_DISCLAIMER)
                .doesNotContain("untrusted raw response");
        verify(answerMapper).update(isNull(), answerUpdateCaptor.capture());
        assertThat(answerUpdateCaptor.getValue().getSqlSegment()).contains("id", "answer_status");
        assertThat(answerUpdateCaptor.getValue().getParamNameValuePairs().values()).contains("GENERATING");
        assertThat(answerUpdateCaptor.getValue().getSqlSet()).contains("answer_status", "refusal_code", "citation_coverage");
        assertThat(answerUpdateCaptor.getValue().getParamNameValuePairs().values()).contains("COMPLETED", new BigDecimal("100.00"));
        verify(claimMapper, org.mockito.Mockito.times(2)).insert(claimCaptor.capture());
        assertThat(claimCaptor.getAllValues()).extracting(QaAnswerClaim::getSupportStatus).containsOnly("SUPPORTED");
        verify(citationMapper, org.mockito.Mockito.times(3)).insert(citationCaptor.capture());
        assertThat(citationCaptor.getAllValues()).extracting(QaAnswerCitation::getChunkRefId)
                .containsExactly(11L, 11L, 12L);
        assertThat(citationCaptor.getAllValues()).extracting(QaAnswerCitation::getSourceTitleSnapshot)
                .containsOnly("trusted title");
        verify(runMapper).update(isNull(), runUpdateCaptor.capture());
        assertThat(runUpdateCaptor.getValue().getSqlSet())
                .contains("retrieval_trace", "model_provider", "error_code", "error_message");
        assertThat(runUpdateCaptor.getValue().getParamNameValuePairs().values())
                .contains("OPENAI_COMPATIBLE");
        assertThat(result.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(result.citations()).extracting(c -> c.chunkRefId()).containsExactly(11L, 11L, 12L);
    }

    @Test
    void rejectsUngroundedCompletionBeforeAnyWrite() {
        RagRetrievalHit trusted = hit(11L, 21L, 0.91, "trusted quote");
        RagRetrievalHit untrusted = hit(99L, 199L, 0.71, "untrusted quote");
        EvidenceContext evidence = context(trusted);
        List<StructuredLegalAnswer> invalidAnswers = List.of(
                new StructuredLegalAnswer("empty", List.of(), List.of(), List.of(), List.of(), "ignored"),
                new StructuredLegalAnswer("procedure", List.of(new StructuredLegalAnswer.Claim(
                        1, StructuredLegalAnswer.ClaimType.PROCEDURE, "step", List.of(trusted))),
                        List.of(), List.of(), List.of(), "ignored"),
                new StructuredLegalAnswer("uncited", List.of(new StructuredLegalAnswer.Claim(
                        1, StructuredLegalAnswer.ClaimType.CONCLUSION, "claim", List.of())),
                        List.of(), List.of(), List.of(), "ignored"),
                new StructuredLegalAnswer("untrusted", List.of(new StructuredLegalAnswer.Claim(
                        1, StructuredLegalAnswer.ClaimType.CONCLUSION, "claim", List.of(untrusted))),
                        List.of(), List.of(), List.of(), "ignored"));

        for (StructuredLegalAnswer invalid : invalidAnswers) {
            assertThatThrownBy(() -> service.complete(preparation(), invalid, evidence,
                    new ChatGenerationResponse("raw", "model", "stop", 1, 1), Duration.ofMillis(1)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("QA terminal persistence failed");
        }

        verifyNoInteractions(messageMapper, answerMapper, claimMapper, citationMapper, runMapper);
    }
    @Test
    void persistsFixedSafeTerminalContentForInsufficientRefusedAndFailedOutcomes() {
        var insufficient = service.insufficient(preparation());
        var refused = service.refused(preparation(), "PROHIBITED_ASSISTANCE");
        var failed = service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 502);

        verify(answerMapper, org.mockito.Mockito.times(3)).update(isNull(), answerUpdateCaptor.capture());
        assertThat(answerUpdateCaptor.getAllValues()).allSatisfy(update -> {
            assertThat(update.getSqlSet()).contains("answer_status", "refusal_code", "citation_coverage");
        });
        assertThat(insufficient.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(insufficient.conclusionSummary()).contains("法律依据不足");
        assertThat(refused.status()).isEqualTo(QaAnswerStatus.REFUSED);
        assertThat(failed.status()).isEqualTo(QaAnswerStatus.FAILED);
        assertThat(failed.diagnosticCode()).isEqualTo("CHAT_PROTOCOL_ERROR");
    }

    @Test
    void rollsBackTheWholeCompletionWhenCitationPersistenceFails() {
        doThrow(new IllegalStateException("database detail")).when(citationMapper).insert(any(QaAnswerCitation.class));
        RagRetrievalHit trusted = hit(11L, 21L, 0.91, "trusted quote");
        StructuredLegalAnswer answer = new StructuredLegalAnswer("conclusion", List.of(
                new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "claim", List.of(trusted))), List.of(), List.of(), List.of(), "ignored");

        assertThatThrownBy(() -> service.complete(preparation(), answer, context(trusted),
                new ChatGenerationResponse("raw", "model", "stop", 1, 1), Duration.ofMillis(1)))
                .isInstanceOf(IllegalStateException.class).hasMessage("database detail");

        assertThat(transactionManager.commits).isEmpty();
        assertThat(transactionManager.rollbacks).hasSize(1);
    }

    @Test
    void failurePersistenceStoresOnlyFixedDiagnosticsAndNeverAnUnsafeCause() {
        service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 502);

        verify(runMapper).update(isNull(), runUpdateCaptor.capture());
        assertThat(runUpdateCaptor.getValue().getSqlSegment()).contains("id", "status");
        assertThat(runUpdateCaptor.getValue().getSqlSet()).contains("error_code", "error_message");
        assertThat(runUpdateCaptor.getValue().getParamNameValuePairs().values()).contains("CHAT_PROTOCOL_ERROR");
    }

    @ParameterizedTest
    @EnumSource(ZeroWrite.class)
    void rollsBackWhenAnyCompletionWriteAffectsNoRows(ZeroWrite zeroWrite) {
        RagRetrievalHit trusted = hit(11L, 21L, 0.91, "trusted quote");
        StructuredLegalAnswer answer = new StructuredLegalAnswer("conclusion", List.of(
                new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "claim", List.of(trusted))), List.of(), List.of(), List.of(), "ignored");
        zeroWrite.stubZero(this);

        assertThatThrownBy(() -> service.complete(preparation(), answer, context(trusted),
                new ChatGenerationResponse("raw", "model", "stop", 1, 1), Duration.ofMillis(1)))
                .isInstanceOf(IllegalStateException.class).hasMessage("QA terminal persistence failed");
        assertThat(transactionManager.commits).isEmpty();
        assertThat(transactionManager.rollbacks).hasSize(1);
    }

    @Test
    void rejectsHttpStatusOutsideThePublicHttpRange() {
        assertThatThrownBy(() -> service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 399))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid QA failure status");
        assertThatThrownBy(() -> service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 600))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid QA failure status");
        service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 400);
        service.fail(preparation(), QaAskDiagnostic.CHAT_PROTOCOL_ERROR, 599);
    }

    @Test
    void completesWithAgentTracePersistedAtomicallyAndPreservesRetrievalTraceArray() throws Exception {
        RagRetrievalHit first = hit(11L, 21L, 0.91, "first trusted quote");
        EvidenceContext context = context(first);
        StructuredLegalAnswer answer = new StructuredLegalAnswer("Partial conclusion", List.of(
                new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "Claim one", List.of(first))),
                List.of(), List.of(), List.of(), "ignored");
        AgentTrace trace = new AgentTrace(
                AgentTrace.Route.AGENT,
                true,
                List.of(new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 1, 12L)),
                List.of(
                        new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)));

        var result = service.complete(preparation(), answer, context,
                new ChatGenerationResponse("raw", "model-x", "stop", 3, 5), Duration.ofMillis(20), trace);

        assertThat(result.agentTrace()).isEqualTo(trace);
        verify(answerMapper).update(isNull(), answerUpdateCaptor.capture());
        assertThat(answerUpdateCaptor.getValue().getSqlSet()).contains("agent_trace");
        String storedTrace = answerUpdateCaptor.getValue().getParamNameValuePairs().values().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(value -> value.contains("\"missing_params\""))
                .findFirst()
                .orElseThrow();
        JsonNode traceNode = new ObjectMapper().readTree(storedTrace);
        assertThat(traceNode.get("version").intValue()).isEqualTo(1);
        assertThat(traceNode.get("partial").booleanValue()).isTrue();
        assertThat(traceNode.get("missing_params").get(0).get("key").asText()).isEqualTo("unpaid_months");

        verify(runMapper).update(isNull(), runUpdateCaptor.capture());
        String retrievalTrace = runUpdateCaptor.getValue().getParamNameValuePairs().values().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(value -> value.contains("chunkRefId"))
                .findFirst()
                .orElseThrow();
        JsonNode retrievalNode = new ObjectMapper().readTree(retrievalTrace);
        assertThat(retrievalNode.isArray()).isTrue();
        assertThat(retrievalNode.get(0).get("chunkRefId").longValue()).isEqualTo(11L);
        assertThat(retrievalNode.get(0).get("documentVersionId").longValue()).isEqualTo(21L);
        assertThat(retrievalNode.get(0).get("rank").intValue()).isEqualTo(1);
    }

    @Test
    void rejectsCompleteWithTraceReferencingNonPublicCitationBeforeWriting() {
        RagRetrievalHit first = hit(11L, 21L, 0.91, "trusted quote");
        StructuredLegalAnswer answer = new StructuredLegalAnswer("conclusion", List.of(
                new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "Claim one", List.of(first))),
                List.of(), List.of(), List.of(), "ignored");
        AgentTrace badTrace = new AgentTrace(
                AgentTrace.Route.AGENT,
                false,
                List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(99))),
                List.of());

        assertThatThrownBy(() -> service.complete(preparation(), answer, context(first),
                new ChatGenerationResponse("raw", "model", "stop", 1, 1), Duration.ofMillis(1), badTrace))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("QA terminal persistence failed");
        verifyNoInteractions(messageMapper, answerMapper, claimMapper, citationMapper, runMapper);
    }

    @Test
    void persistsInsufficientWithMissingParamsTraceAndRejectsPartialInsufficient() {
        AgentTrace trace = new AgentTrace(
                AgentTrace.Route.AGENT,
                false,
                List.of(new AgentTrace.Step(AgentTrace.StepType.TOOL, "i1", ToolRegistry.Tool.CALC_SEVERANCE, null, 2L)),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(new MissingParam("i1", ToolRegistry.Tool.CALC_SEVERANCE, MissingParam.Key.SERVICE_MONTHS, true)));

        var result = service.insufficient(preparation(), trace);

        assertThat(result.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(result.agentTrace()).isEqualTo(trace);
        verify(answerMapper).update(isNull(), answerUpdateCaptor.capture());
        assertThat(answerUpdateCaptor.getValue().getSqlSet()).contains("agent_trace");
        assertThat(answerUpdateCaptor.getValue().getParamNameValuePairs().values())
                .anyMatch(value -> value instanceof String s && s.contains("service_months"));

        AgentTrace partialTrace = new AgentTrace(
                AgentTrace.Route.AGENT, true, List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(new MissingParam("i1", ToolRegistry.Tool.CALC_SEVERANCE, MissingParam.Key.SERVICE_MONTHS, true)));
        assertThatThrownBy(() -> service.insufficient(preparation(), partialTrace))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("partial answers require COMPLETED");
    }

    @Test
    void annotatesEveryPublicCompletionTerminalMethod() throws Exception {
        assertThat(QaAnswerCompletionService.class.getMethod("complete", QaAskPreparation.class,
                StructuredLegalAnswer.class, EvidenceContext.class, ChatGenerationResponse.class, Duration.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
        assertThat(QaAnswerCompletionService.class.getMethod("complete", QaAskPreparation.class,
                StructuredLegalAnswer.class, EvidenceContext.class, ChatGenerationResponse.class, Duration.class,
                AgentTrace.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
        assertThat(QaAnswerCompletionService.class.getMethod("insufficient", QaAskPreparation.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
        assertThat(QaAnswerCompletionService.class.getMethod("insufficient", QaAskPreparation.class, AgentTrace.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
        assertThat(QaAnswerCompletionService.class.getMethod("refused", QaAskPreparation.class, String.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
        assertThat(QaAnswerCompletionService.class.getMethod("fail", QaAskPreparation.class,
                QaAskDiagnostic.class, int.class).isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class)).isTrue();
    }
    private QaAskPreparation preparation() {
        return new QaAskPreparation(1L, "01K00000000000000000000000", "issued-token", 2L, 3L,
                4L, "01K10000000000000000000000", 5L, 6L, "template", "redacted question",
                QaAskPreparation.Disposition.NEW, null);
    }

    private EvidenceContext context(RagRetrievalHit... hits) {
        List<EvidenceContext.Block> blocks = new ArrayList<>();
        for (int index = 0; index < hits.length; index++) {
            blocks.add(new EvidenceContext.Block(index + 1, hits[index], "[" + (index + 1) + "] trusted"));
        }
        return new EvidenceContext(blocks);
    }

    private RagRetrievalHit hit(long chunkId, long versionId, double score, String quote) {
        return new RagRetrievalHit(chunkId, versionId, score, "trusted title", "trusted label", "section",
                "article", "https://trusted.test/law", quote, 1, LocalDate.of(2020, 1, 1), null);
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<TransactionStatus> commits = new ArrayList<>();
        private final List<TransactionStatus> rollbacks = new ArrayList<>();
        @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
        @Override public void commit(TransactionStatus status) { commits.add(status); }
        @Override public void rollback(TransactionStatus status) { rollbacks.add(status); }
    }
    private enum ZeroWrite {
        CLAIM { @Override void stubZero(QaAnswerCompletionServiceTest test) { when(test.claimMapper.insert(any(QaAnswerClaim.class))).thenReturn(0); } },
        CITATION { @Override void stubZero(QaAnswerCompletionServiceTest test) { when(test.citationMapper.insert(any(QaAnswerCitation.class))).thenReturn(0); } },
        ASSISTANT { @Override void stubZero(QaAnswerCompletionServiceTest test) { when(test.messageMapper.updateById(any(QaMessage.class))).thenReturn(0); } },
        ANSWER { @Override void stubZero(QaAnswerCompletionServiceTest test) { when(test.answerMapper.update(isNull(), any())).thenReturn(0); } },
        RUN { @Override void stubZero(QaAnswerCompletionServiceTest test) { when(test.runMapper.update(isNull(), any())).thenReturn(0); } };
        abstract void stubZero(QaAnswerCompletionServiceTest test);
    }
}
