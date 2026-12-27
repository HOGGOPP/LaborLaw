package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.AiPrompt;
import com.laborlaw.ragkbdemo.entity.AiPromptVersion;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptVersionMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
import com.laborlaw.ragkbdemo.security.QaSessionAccessVerifier;
import com.laborlaw.ragkbdemo.security.SessionTokenService;
import com.laborlaw.ragkbdemo.support.PublicIdGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QaAskPreparationServiceTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String ANSWER_ID = "01K10000000000000000000000";
    private static final String RUN_ID = "01K20000000000000000000000";
    private static final LocalDate DATE = LocalDate.of(2026, 7, 25);

    private TransactionTemplate transactionTemplate;
    private RecordingTransactionManager transactionManager;
    @Mock private QaSessionMapper sessionMapper;
    @Mock private QaMessageMapper messageMapper;
    @Mock private QaAnswerMapper answerMapper;
    @Mock private QaAnswerClaimMapper claimMapper;
    @Mock private QaAnswerCitationMapper citationMapper;
    @Mock private AiGenerationRunMapper generationRunMapper;
    @Mock private AiPromptMapper promptMapper;
    @Mock private AiPromptVersionMapper promptVersionMapper;
    @Mock private SessionTokenService tokenService;
    private QaSessionAccessVerifier sessionAccessVerifier;
    @Mock private QuestionRedactor questionRedactor;
    @Mock private PublicIdGenerator publicIdGenerator;
    @Captor private ArgumentCaptor<QaSession> sessionCaptor;
    @Captor private ArgumentCaptor<QaMessage> messageCaptor;
    @Captor private ArgumentCaptor<QaAnswer> answerCaptor;
    @Captor private ArgumentCaptor<AiGenerationRun> runCaptor;

    private QaAskProperties properties;
    private QaAskPreparationService service;

    @BeforeEach
    void setUp() {
        properties = new QaAskProperties();
        transactionManager = new RecordingTransactionManager();
        transactionTemplate = new TransactionTemplate(transactionManager);
        sessionAccessVerifier = new QaSessionAccessVerifier(tokenService);
        service = new QaAskPreparationService(transactionTemplate, sessionMapper, messageMapper,
                answerMapper, claimMapper, citationMapper, generationRunMapper, promptMapper,
                promptVersionMapper, tokenService, sessionAccessVerifier, questionRedactor, publicIdGenerator,
                new ObjectMapper(), properties);
        when(publicIdGenerator.nextId()).thenReturn(SESSION_ID, ANSWER_ID, RUN_ID);
        AiPrompt prompt = new AiPrompt();
        prompt.setId(71L);
        prompt.setPromptCode("LABOR_LAW_QA");
        prompt.setStatus("ACTIVE");
        prompt.setCurrentVersionId(72L);
        when(promptMapper.selectOne(any())).thenReturn(prompt);
        AiPromptVersion version = new AiPromptVersion();
        version.setId(72L);
        version.setPromptId(71L);
        version.setStatus("ACTIVE");
        version.setTemplateText("structured template");
        when(promptVersionMapper.selectById(72L)).thenReturn(version);
        doAnswer(assignIds()).when(sessionMapper).insert(any(QaSession.class));
        doAnswer(assignIds()).when(messageMapper).insert(any(QaMessage.class));
        doAnswer(assignIds()).when(answerMapper).insert(any(QaAnswer.class));
        doAnswer(assignIds()).when(generationRunMapper).insert(any(AiGenerationRun.class));
    }

    @Test
    void createsAHashedAnonymousSessionAndPreparationRowsWithoutPersistingRawToken() {
        SessionTokenService.SessionToken issued = new SessionTokenService.SessionToken("raw-token", "a".repeat(64));
        when(tokenService.issue()).thenReturn(issued);
        when(questionRedactor.redact("my phone is 13800138000")).thenReturn("my phone is [REDACTED_MOBILE]");

        QaAskPreparation preparation = service.prepare(newSessionCommand());

        verify(sessionMapper).insert(sessionCaptor.capture());
        QaSession session = sessionCaptor.getValue();
        assertThat(session.getPublicId()).isEqualTo(SESSION_ID);
        assertThat(session.getAccessTokenHash()).isEqualTo(issued.sha256());
        assertThat(session.getAccessTokenHash()).doesNotContain(issued.rawToken());
        assertThat(session.getStatus()).isEqualTo("ACTIVE");
        assertThat(session.getExpiresAt()).isAfter(session.getLastActiveAt());
        verify(messageMapper, times(2)).insert(messageCaptor.capture());
        List<QaMessage> messages = messageCaptor.getAllValues();
        assertThat(messages).extracting(QaMessage::getRole).containsExactly("USER", "ASSISTANT");
        assertThat(messages).extracting(QaMessage::getSeqNo).containsExactly(1, 2);
        assertThat(messages.get(0).getContentRedacted()).isEqualTo("my phone is [REDACTED_MOBILE]");
        assertThat(messages.get(1).getContentRedacted()).isEmpty();
        assertThat(messages.get(0).getContentRedacted()).doesNotContain("13800138000");
        verify(answerMapper).insert(answerCaptor.capture());
        assertThat(answerCaptor.getValue().getAnswerStatus()).isEqualTo("GENERATING");
        verify(generationRunMapper).insert(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo("RUNNING");
        assertThat(runCaptor.getValue().getPromptVersionId()).isEqualTo(72L);
        assertThat(preparation.issuedSessionToken()).isEqualTo(issued.rawToken());
        assertThat(preparation.disposition()).isEqualTo(QaAskPreparation.Disposition.NEW);
    }

    @Test
    void validatesAnExistingActiveSessionTokenBeforeWriting() {
        QaSession session = activeSession();
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(questionRedactor.redact("question")).thenReturn("question");
        when(messageMapper.selectMaxSequence(10L)).thenReturn(4);

        QaAskPreparation preparation = service.prepare(existingCommand("presented-token"));

        assertThat(preparation.sessionInternalId()).isEqualTo(10L);
        verify(sessionMapper).selectByPublicIdForUpdate(SESSION_ID);
        verify(messageMapper).selectIdempotentQuestion(10L, "request-1");
        verify(messageMapper).selectMaxSequence(10L);
        verify(sessionMapper).updateById(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().getLastActiveAt()).isNotNull();
    }

    @Test
    void rejectsMissingAndMismatchedExistingSessionTokensWithoutWriting() {
        QaSession session = activeSession();
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);

        assertThatThrownBy(() -> service.prepare(existingCommand(null)))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(401));
        when(tokenService.matches("wrong-token", session.getAccessTokenHash())).thenReturn(false);
        assertThatThrownBy(() -> service.prepare(existingCommand("wrong-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
        verify(messageMapper, never()).insert(any(QaMessage.class));
    }

    @Test
    void rejectsExpiredAndClosedSessionsWithoutWriting() {
        QaSession expired = activeSession();
        expired.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(expired);
        when(tokenService.matches("presented-token", expired.getAccessTokenHash())).thenReturn(true);

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
        QaSession closed = activeSession();
        closed.setStatus("CLOSED");
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(closed);
        when(tokenService.matches("presented-token", closed.getAccessTokenHash())).thenReturn(true);
        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
        verify(messageMapper, never()).insert(any(QaMessage.class));
    }

    @Test
    void restoresTheCompleteTerminalDuplicateAndUpdatesSessionActivityWithoutWrites() {
        QaSession session = activeSession();
        LocalDateTime previousActivity = LocalDateTime.now().minusHours(1);
        session.setLastActiveAt(previousActivity);
        QaMessage question = questionMessage(100L);
        QaMessage assistant = assistantMessage(101L);
        QaAnswer answer = answer(300L, "COMPLETED");
        answer.setConclusionSummary("persisted conclusion");
        answer.setActionSteps("[\"step one\",\"step two\"]");
        answer.setEvidenceChecklist("[\"contract\"]");
        answer.setCautions("[\"deadline\"]");
        answer.setDisclaimerText("persisted disclaimer");
        AiGenerationRun run = run(400L, "SUCCEEDED");
        QaAnswerClaim claim = claim(500L, 300L);
        QaAnswerCitation citation = citation(500L, 2, 11L, 22L, new BigDecimal("0.91"));
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(messageMapper.selectIdempotentQuestion(10L, "request-1")).thenReturn(question);
        when(messageMapper.selectById(101L)).thenReturn(assistant);
        when(answerMapper.selectOne(any())).thenReturn(answer);
        when(generationRunMapper.selectOne(any())).thenReturn(run);
        when(claimMapper.selectList(any())).thenReturn(List.of(claim));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation));

        QaAskPreparation preparation = service.prepare(existingCommand("presented-token"));

        assertThat(preparation.disposition()).isEqualTo(QaAskPreparation.Disposition.TERMINAL);
        assertThat(preparation.persistedResult().status().name()).isEqualTo("COMPLETED");
        assertThat(preparation.persistedResult().conclusionSummary()).isEqualTo("persisted conclusion");
        assertThat(preparation.persistedResult().actionSteps()).containsExactly("step one", "step two");
        assertThat(preparation.persistedResult().evidenceChecklist()).containsExactly("contract");
        assertThat(preparation.persistedResult().cautions()).containsExactly("deadline");
        assertThat(preparation.persistedResult().disclaimer()).isEqualTo("persisted disclaimer");
        assertThat(preparation.persistedResult().citations()).containsExactly(
                new com.laborlaw.ragkbdemo.domain.qa.QaAskCitation(
                        2, 11L, 22L, "source title", "source label", "section",
                        "article", "trusted quote", "https://example.test/law", new BigDecimal("0.91")));
        verify(sessionMapper).updateById(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().getLastActiveAt()).isAfter(previousActivity);
        verify(messageMapper, never()).insert(any(QaMessage.class));
        verify(answerMapper, never()).insert(any(QaAnswer.class));
        verify(generationRunMapper, never()).insert(any(AiGenerationRun.class));
    }

    @Test
    void returnsRunningDuplicateContextWithoutAnyNewWrites() {
        QaSession session = activeSession();
        QaMessage question = questionMessage(100L);
        QaMessage assistant = assistantMessage(101L);
        QaAnswer answer = answer(300L, "GENERATING");
        AiGenerationRun run = run(400L, "RUNNING");
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(messageMapper.selectIdempotentQuestion(10L, "request-1")).thenReturn(question);
        when(messageMapper.selectById(101L)).thenReturn(assistant);
        when(answerMapper.selectOne(any())).thenReturn(answer);
        when(generationRunMapper.selectOne(any())).thenReturn(run);

        QaAskPreparation preparation = service.prepare(existingCommand("presented-token"));

        assertThat(preparation.disposition()).isEqualTo(QaAskPreparation.Disposition.GENERATING);
        assertThat(preparation.persistedResult().status().name()).isEqualTo("GENERATING");
        assertThat(preparation.persistedResult().actionSteps()).isEmpty();
        assertThat(preparation.persistedResult().evidenceChecklist()).isEmpty();
        assertThat(preparation.persistedResult().cautions()).isEmpty();
        assertThat(preparation.persistedResult().citations()).isEmpty();
        verify(claimMapper, never()).selectList(any());
        verify(citationMapper, never()).selectList(any());
        verify(sessionMapper).updateById(sessionCaptor.capture());
        assertThat(sessionCaptor.getValue().getLastActiveAt()).isNotNull();
        verify(messageMapper, never()).insert(any(QaMessage.class));
        verify(answerMapper, never()).insert(any(QaAnswer.class));
    }

    @Test
    void rejectsMalformedPersistedListsWithAFixedSafeFailure() {
        QaAnswer answer = answer(300L, "COMPLETED");
        answer.setActionSteps("provider-secret-not-json");
        stubExistingDuplicate(answer);

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(500);
                    assertThat(exception).hasMessage("QA persisted state is unavailable");
                    assertThat(exception.getMessage()).doesNotContain("provider-secret-not-json");
                    assertThat(exception.getCause()).isNull();
                });
    }

    @Test
    void rejectsNonStringPersistedListElementsWithAFixedSafeFailure() {
        QaAnswer answer = answer(300L, "COMPLETED");
        answer.setActionSteps("[1]");
        stubExistingDuplicate(answer);

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(500);
                    assertThat(exception).hasMessage("QA persisted state is unavailable");
                    assertThat(exception.getCause()).isNull();
                });
    }

    @Test
    void rejectsPersistedCitationWithoutARequiredScoreWithAFixedSafeFailure() {
        QaAnswer answer = answer(300L, "COMPLETED");
        stubExistingDuplicate(answer);
        QaAnswerClaim claim = claim(500L, 300L);
        when(claimMapper.selectList(any())).thenReturn(List.of(claim));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(500L, 1, 11L, 22L, null)));

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(500);
                    assertThat(exception).hasMessage("QA persisted state is unavailable");
                    assertThat(exception.getCause()).isNull();
                });
    }

    @Test
    void mapperAnnotationsLockTheSessionButNotTheMaximumSequenceAggregate() throws Exception {
        var sessionSelect = QaSessionMapper.class
                .getMethod("selectByPublicIdForUpdate", String.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class);
        var maxSequenceSelect = QaMessageMapper.class
                .getMethod("selectMaxSequence", long.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class);

        assertThat(String.join(" ", sessionSelect.value()).toUpperCase()).contains("FOR UPDATE");
        assertThat(String.join(" ", maxSequenceSelect.value()).toUpperCase()).doesNotContain("FOR UPDATE");
    }
    @Test
    void locksTheSessionBeforeReadingItsMaximumSequence() {
        QaSession session = activeSession();
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(questionRedactor.redact("question")).thenReturn("question");
        when(messageMapper.selectMaxSequence(10L)).thenReturn(8);

        service.prepare(existingCommand("presented-token"));

        var order = org.mockito.Mockito.inOrder(sessionMapper, messageMapper);
        order.verify(sessionMapper).selectByPublicIdForUpdate(SESSION_ID);
        order.verify(messageMapper).selectMaxSequence(10L);
        verify(messageMapper, times(2)).insert(messageCaptor.capture());
        assertThat(messageCaptor.getAllValues()).extracting(QaMessage::getSeqNo).containsExactly(9, 10);
    }

    @Test
    void retriesOnlySequenceUniqueConflictsUsingFreshTransactionsUpToConfiguredLimit() {
        QaSession session = activeSession();
        properties.setSequenceRetries(2);
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(questionRedactor.redact("question")).thenReturn("question");
        when(messageMapper.selectMaxSequence(10L)).thenReturn(0, 2);
        doAnswer(assignIds()).doThrow(new DuplicateKeyException("uk_session_seq"))
                .doAnswer(assignIds()).doAnswer(assignIds())
                .when(messageMapper).insert(any(QaMessage.class));

        QaAskPreparation preparation = service.prepare(existingCommand("presented-token"));

        assertThat(preparation.disposition()).isEqualTo(QaAskPreparation.Disposition.NEW);
        assertThat(transactionManager.begins).hasSize(2);
        assertThat(transactionManager.rollbacks).containsExactly(transactionManager.begins.get(0));
        assertThat(transactionManager.commits).containsExactly(transactionManager.begins.get(1));
        assertThat(transactionManager.begins.get(0)).isNotSameAs(transactionManager.begins.get(1));
        verify(messageMapper, times(4)).insert(any(QaMessage.class));
    }

    @Test
    void doesNotRetryNonSequenceDataAccessFailures() {
        QaSession session = activeSession();
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(questionRedactor.redact("question")).thenReturn("question");
        doThrow(new DataAccessResourceFailureException("database unavailable"))
                .when(messageMapper).insert(any(QaMessage.class));

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(transactionManager.begins).hasSize(1);
        assertThat(transactionManager.rollbacks).containsExactly(transactionManager.begins.get(0));
        assertThat(transactionManager.commits).isEmpty();
    }

    @Test
    void failsSafelyWhenTheCurrentPromptConfigurationIsUnavailable() {
        when(tokenService.issue()).thenReturn(new SessionTokenService.SessionToken("raw-token", "a".repeat(64)));
        when(promptMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.prepare(newSessionCommand()))
                .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(503);
                    assertThat(exception).hasMessage("QA generation configuration is unavailable");
                });
        verify(messageMapper, never()).insert(any(QaMessage.class));
    }

    @Test
    void stopsRetryingSequenceConflictsAtTheConfiguredAttemptCount() {
        QaSession session = activeSession();
        properties.setSequenceRetries(2);
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(questionRedactor.redact("question")).thenReturn("question");
        doThrow(new DuplicateKeyException("uk_session_seq"))
                .when(messageMapper).insert(any(QaMessage.class));

        assertThatThrownBy(() -> service.prepare(existingCommand("presented-token")))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(transactionManager.begins).hasSize(2);
        assertThat(transactionManager.rollbacks).containsExactlyElementsOf(transactionManager.begins);
        assertThat(transactionManager.commits).isEmpty();
    }

    @Test
    void failsSafelyWhenTheCurrentPromptVersionIsMissing() {
        AiPrompt promptWithoutVersion = new AiPrompt();
        promptWithoutVersion.setId(71L);
        promptWithoutVersion.setPromptCode("LABOR_LAW_QA");
        promptWithoutVersion.setStatus("ACTIVE");
        when(promptMapper.selectOne(any())).thenReturn(promptWithoutVersion);

        assertThatThrownBy(() -> service.prepare(newSessionCommand()))
                .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                    assertThat(exception.getStatusCode()).isEqualTo(503);
                    assertThat(exception).hasMessage("QA generation configuration is unavailable");
                });
        verify(messageMapper, never()).insert(any(QaMessage.class));
    }
    @Test
    void passesSupportsAgentTraceAndVerifiedContinuationIntoExtendedPreparation() {
        QaSession session = activeSession();
        QaAnswer parent = answer(300L, "COMPLETED");
        parent.setAgentTrace(new AgentTraceCodec(new ObjectMapper()).encode(partialTrace()));
        Continuation continuation = new Continuation(
                ANSWER_ID, "i2", java.util.Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));
        QaAskCommand command = new QaAskCommand(
                SESSION_ID, "request-cont-1", "question", "CN", DATE, "presented-token", true, continuation);
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(answerMapper.selectByPublicIdAndSessionId(ANSWER_ID, 10L)).thenReturn(parent);
        when(questionRedactor.redact("question")).thenReturn("question");
        when(messageMapper.selectMaxSequence(10L)).thenReturn(2);

        QaAskPreparation preparation = service.prepare(command);

        assertThat(preparation.supportsAgentTrace()).isTrue();
        assertThat(preparation.continuation()).isEqualTo(continuation);
        verify(answerMapper).selectByPublicIdAndSessionId(ANSWER_ID, 10L);
    }

    @Test
    void rejectsCrossSessionContinuationBeforeAnyWrite() {
        QaSession session = activeSession();
        Continuation continuation = new Continuation(
                ANSWER_ID, "i2", java.util.Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));
        QaAskCommand command = new QaAskCommand(
                SESSION_ID, "request-cont-2", "question", "CN", DATE, "presented-token", true, continuation);
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(answerMapper.selectByPublicIdAndSessionId(ANSWER_ID, 10L)).thenReturn(null);

        assertThatThrownBy(() -> service.prepare(command))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
        verify(messageMapper, never()).insert(any(QaMessage.class));
        verify(answerMapper, never()).insert(any(QaAnswer.class));
    }

    @Test
    void replaysPartialAnswerWithTraceForOptedInClientAndDowngradesForLegacyClient() {
        QaAnswer answer = answer(300L, "COMPLETED");
        answer.setConclusionSummary("partial summary");
        answer.setActionSteps("[\"partial step\"]");
        answer.setEvidenceChecklist("[\"partial evidence\"]");
        answer.setCautions("[\"partial caution\"]");
        answer.setDisclaimerText("persisted disclaimer");
        answer.setAgentTrace(new AgentTraceCodec(new ObjectMapper()).encode(partialTrace()));
        stubExistingDuplicate(answer);
        QaAnswerClaim claim = claim(500L, 300L);
        QaAnswerCitation citation = citation(500L, 1, 11L, 22L, new BigDecimal("0.91"));
        when(claimMapper.selectList(any())).thenReturn(List.of(claim));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation));

        QaAskCommand optedIn = new QaAskCommand(
                SESSION_ID, "request-1", "question", "CN", DATE, "presented-token", true, null);
        QaAskPreparation optedInPrep = service.prepare(optedIn);
        assertThat(optedInPrep.supportsAgentTrace()).isTrue();
        assertThat(optedInPrep.persistedResult().status().name()).isEqualTo("COMPLETED");
        assertThat(optedInPrep.persistedResult().agentTrace()).isNotNull();
        assertThat(optedInPrep.persistedResult().agentTrace().partial()).isTrue();
        assertThat(optedInPrep.persistedResult().citations()).hasSize(1);

        QaAskPreparation legacyPrep = service.prepare(existingCommand("presented-token"));
        assertThat(legacyPrep.supportsAgentTrace()).isFalse();
        assertThat(legacyPrep.persistedResult().status().name()).isEqualTo("INSUFFICIENT");
        assertThat(legacyPrep.persistedResult().conclusionSummary())
                .isEqualTo(QaAnswerCompletionService.INSUFFICIENT_MESSAGE);
        assertThat(legacyPrep.persistedResult().actionSteps()).isEmpty();
        assertThat(legacyPrep.persistedResult().evidenceChecklist()).isEmpty();
        assertThat(legacyPrep.persistedResult().cautions()).isEmpty();
        assertThat(legacyPrep.persistedResult().citations()).isEmpty();
        assertThat(legacyPrep.persistedResult().agentTrace()).isNull();
    }

    @Test
    void stripsTraceForLegacyClientOnNonPartialReplayAndIgnoresCorruptTrace() {
        QaAnswer answer = answer(300L, "COMPLETED");
        answer.setConclusionSummary("full summary");
        answer.setAgentTrace(new AgentTraceCodec(new ObjectMapper()).encode(new AgentTrace(
                AgentTrace.Route.AGENT, false, List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1))),
                List.of())));
        stubExistingDuplicate(answer);
        QaAnswerClaim claim = claim(500L, 300L);
        QaAnswerCitation citation = citation(500L, 1, 11L, 22L, new BigDecimal("0.91"));
        when(claimMapper.selectList(any())).thenReturn(List.of(claim));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation));

        QaAskPreparation legacyPrep = service.prepare(existingCommand("presented-token"));
        assertThat(legacyPrep.persistedResult().status().name()).isEqualTo("COMPLETED");
        assertThat(legacyPrep.persistedResult().conclusionSummary()).isEqualTo("full summary");
        assertThat(legacyPrep.persistedResult().citations()).hasSize(1);
        assertThat(legacyPrep.persistedResult().agentTrace()).isNull();

        answer.setAgentTrace("{\"version\":99,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}");
        QaAskCommand optedIn = new QaAskCommand(
                SESSION_ID, "request-1", "question", "CN", DATE, "presented-token", true, null);
        QaAskPreparation optedInPrep = service.prepare(optedIn);
        assertThat(optedInPrep.persistedResult().status().name()).isEqualTo("COMPLETED");
        assertThat(optedInPrep.persistedResult().agentTrace()).isNull();
    }

    @Test
    void hasNoExternalGatewayDependency() {
        assertThat(QaAskPreparationService.class.getDeclaredConstructors())
                .allSatisfy(constructor -> assertThat(constructor.getParameterTypes())
                        .noneMatch(type -> type.getPackageName().contains("gateway")));
    }

    private AgentTrace partialTrace() {
        return new AgentTrace(
                AgentTrace.Route.AGENT,
                true,
                List.of(
                        new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 3, 15L),
                        new AgentTrace.Step(AgentTrace.StepType.TOOL, "i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, null, 1L)),
                List.of(
                        new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)));
    }

    private QaAskCommand newSessionCommand() {
        return new QaAskCommand(null, "request-1", "my phone is 13800138000", "CN", DATE, null);
    }

    private QaAskCommand existingCommand(String token) {
        return new QaAskCommand(SESSION_ID, "request-1", "question", "CN", DATE, token);
    }

    private QaSession activeSession() {
        QaSession session = new QaSession();
        session.setId(10L);
        session.setPublicId(SESSION_ID);
        session.setStatus("ACTIVE");
        session.setAccessTokenHash("b".repeat(64));
        session.setExpiresAt(LocalDateTime.now().plusDays(1));
        return session;
    }

    private QaMessage questionMessage(long id) {
        QaMessage message = new QaMessage();
        message.setId(id);
        message.setSessionId(10L);
        message.setSeqNo(1);
        message.setClientRequestId("request-1");
        message.setRole("USER");
        message.setContentRedacted("question");
        return message;
    }

    private QaMessage assistantMessage(long id) {
        QaMessage message = new QaMessage();
        message.setId(id);
        message.setSessionId(10L);
        message.setSeqNo(2);
        message.setRole("ASSISTANT");
        message.setContentRedacted("");
        return message;
    }

    private QaAnswer answer(long id, String status) {
        QaAnswer answer = new QaAnswer();
        answer.setId(id);
        answer.setPublicId(ANSWER_ID);
        answer.setMessageId(101L);
        answer.setQuestionMessageId(100L);
        answer.setAnswerStatus(status);
        return answer;
    }

    private AiGenerationRun run(long id, String status) {
        AiGenerationRun run = new AiGenerationRun();
        run.setId(id);
        run.setRunKey(RUN_ID);
        run.setPromptVersionId(72L);
        run.setStatus(status);
        return run;
    }

    private void stubExistingDuplicate(QaAnswer answer) {
        QaSession session = activeSession();
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(messageMapper.selectIdempotentQuestion(10L, "request-1")).thenReturn(questionMessage(100L));
        when(messageMapper.selectById(101L)).thenReturn(assistantMessage(101L));
        when(answerMapper.selectOne(any())).thenReturn(answer);
        when(generationRunMapper.selectOne(any())).thenReturn(run(400L, "SUCCEEDED"));
    }

    private QaAnswerClaim claim(long id, long answerId) {
        QaAnswerClaim claim = new QaAnswerClaim();
        claim.setId(id);
        claim.setAnswerId(answerId);
        claim.setClaimNo(1);
        claim.setClaimType("CONCLUSION");
        claim.setClaimText("persisted claim");
        claim.setSupportStatus("SUPPORTED");
        return claim;
    }

    private QaAnswerCitation citation(
            long claimId,
            int citationNo,
            long chunkRefId,
            long documentVersionId,
            BigDecimal relevanceScore) {
        QaAnswerCitation citation = new QaAnswerCitation();
        citation.setClaimId(claimId);
        citation.setCitationNo(citationNo);
        citation.setChunkRefId(chunkRefId);
        citation.setDocumentVersionId(documentVersionId);
        citation.setSourceTitleSnapshot("source title");
        citation.setSourceLabelSnapshot("source label");
        citation.setSectionSnapshot("section");
        citation.setArticleNoSnapshot("article");
        citation.setQuoteSnapshot("trusted quote");
        citation.setSourceUrlSnapshot("https://example.test/law");
        citation.setRelevanceScore(relevanceScore);
        return citation;
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<TransactionStatus> begins = new ArrayList<>();
        private final List<TransactionStatus> commits = new ArrayList<>();
        private final List<TransactionStatus> rollbacks = new ArrayList<>();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            TransactionStatus status = new SimpleTransactionStatus();
            begins.add(status);
            return status;
        }

        @Override
        public void commit(TransactionStatus status) {
            commits.add(status);
        }

        @Override
        public void rollback(TransactionStatus status) {
            rollbacks.add(status);
        }
    }
    private org.mockito.stubbing.Answer<Integer> assignIds() {
        AtomicLong ids = new AtomicLong(10L);
        return invocation -> {
            Object value = invocation.getArgument(0);
            if (value instanceof QaSession session) session.setId(ids.incrementAndGet());
            if (value instanceof QaMessage message) message.setId(ids.incrementAndGet());
            if (value instanceof QaAnswer answer) answer.setId(ids.incrementAndGet());
            if (value instanceof AiGenerationRun run) run.setId(ids.incrementAndGet());
            return 1;
        };
    }
}
