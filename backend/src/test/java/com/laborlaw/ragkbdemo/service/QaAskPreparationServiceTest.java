package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.AiPrompt;
import com.laborlaw.ragkbdemo.entity.AiPromptVersion;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptVersionMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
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
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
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

    @Mock private TransactionTemplate transactionTemplate;
    @Mock private QaSessionMapper sessionMapper;
    @Mock private QaMessageMapper messageMapper;
    @Mock private QaAnswerMapper answerMapper;
    @Mock private AiGenerationRunMapper generationRunMapper;
    @Mock private AiPromptMapper promptMapper;
    @Mock private AiPromptVersionMapper promptVersionMapper;
    @Mock private SessionTokenService tokenService;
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
        service = new QaAskPreparationService(transactionTemplate, sessionMapper, messageMapper,
                answerMapper, generationRunMapper, promptMapper, promptVersionMapper, tokenService,
                questionRedactor, publicIdGenerator, properties);
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            TransactionCallback<QaAskPreparation> callback = invocation.getArgument(0);
            return callback.doInTransaction(org.mockito.Mockito.mock(TransactionStatus.class));
        });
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
    void returnsTerminalDuplicateWithoutAnyNewWrites() {
        QaSession session = activeSession();
        QaMessage question = questionMessage(100L);
        QaMessage assistant = assistantMessage(101L);
        QaAnswer answer = answer(300L, "COMPLETED");
        AiGenerationRun run = run(400L, "SUCCEEDED");
        when(sessionMapper.selectByPublicIdForUpdate(SESSION_ID)).thenReturn(session);
        when(tokenService.matches("presented-token", session.getAccessTokenHash())).thenReturn(true);
        when(messageMapper.selectIdempotentQuestion(10L, "request-1")).thenReturn(question);
        when(messageMapper.selectById(101L)).thenReturn(assistant);
        when(answerMapper.selectOne(any())).thenReturn(answer);
        when(generationRunMapper.selectOne(any())).thenReturn(run);

        QaAskPreparation preparation = service.prepare(existingCommand("presented-token"));

        assertThat(preparation.disposition()).isEqualTo(QaAskPreparation.Disposition.TERMINAL);
        assertThat(preparation.persistedResult().status().name()).isEqualTo("COMPLETED");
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
        verify(messageMapper, never()).insert(any(QaMessage.class));
        verify(answerMapper, never()).insert(any(QaAnswer.class));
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
        verify(transactionTemplate, times(2)).execute(any());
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
        verify(transactionTemplate).execute(any());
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
        verify(transactionTemplate, times(2)).execute(any());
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
    void hasNoExternalGatewayDependency() {
        assertThat(QaAskPreparationService.class.getDeclaredConstructors())
                .allSatisfy(constructor -> assertThat(constructor.getParameterTypes())
                        .noneMatch(type -> type.getPackageName().contains("gateway")));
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
