package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QaGenerationRecoveryServiceTest {
    private static final Instant CUTOFF = Instant.parse("2026-07-26T00:00:00Z");
    @Mock private QaAnswerMapper answerMapper;
    @Mock private AiGenerationRunMapper runMapper;
    @Captor private ArgumentCaptor<QaAnswer> answerCaptor;
    @Captor private ArgumentCaptor<UpdateWrapper<QaAnswer>> answerUpdateCaptor;
    @Captor private ArgumentCaptor<UpdateWrapper<AiGenerationRun>> runUpdateCaptor;
    @Captor private ArgumentCaptor<AiGenerationRun> runCaptor;
    @Captor private ArgumentCaptor<QueryWrapper<QaAnswer>> answerQueryCaptor;
    @Captor private ArgumentCaptor<QueryWrapper<AiGenerationRun>> runQueryCaptor;
    private RecordingTransactionManager transactionManager;
    private QaGenerationRecoveryService service;

    @BeforeEach
    void setUp() {
        transactionManager = new RecordingTransactionManager();
        service = new QaGenerationRecoveryService(new TransactionTemplate(transactionManager), answerMapper, runMapper);
        org.mockito.Mockito.lenient().when(answerMapper.update(isNull(), any())).thenReturn(1);
        org.mockito.Mockito.lenient().when(runMapper.update(isNull(), any())).thenReturn(1);
    }

    @Test
    void failsEveryLockedStaleRunningRunAndUsesQualifiedBoundParameters() {
        QaAnswer stale = answer(7L, "GENERATING");
        AiGenerationRun first = run(8L, 7L, "RUNNING");
        AiGenerationRun second = run(9L, 7L, "RUNNING");
        when(answerMapper.selectList(any())).thenReturn(List.of(stale), List.of());
        when(runMapper.selectList(any())).thenReturn(List.of(first, second));

        int recovered = service.failStale(CUTOFF);

        assertThat(recovered).isEqualTo(1);
        verify(answerMapper).update(isNull(), answerUpdateCaptor.capture());
        assertThat(answerUpdateCaptor.getValue().getSqlSegment()).contains("id", "answer_status");
        assertThat(answerUpdateCaptor.getValue().getParamNameValuePairs().values()).contains("GENERATING");
        assertThat(answerUpdateCaptor.getValue().getSqlSet()).contains("answer_status", "refusal_code", "citation_coverage", "agent_trace");
        verify(runMapper, org.mockito.Mockito.times(2)).update(isNull(), runUpdateCaptor.capture());
        assertThat(runUpdateCaptor.getAllValues()).allSatisfy(update -> {
            assertThat(update.getSqlSegment()).contains("id", "status");
            assertThat(update.getParamNameValuePairs().values()).contains("RUNNING");
            assertThat(update.getSqlSet()).contains("error_code", "error_message");
        });
        verify(answerMapper, org.mockito.Mockito.times(2)).selectList(answerQueryCaptor.capture());
        QueryWrapper<QaAnswer> answerQuery = answerQueryCaptor.getAllValues().get(0);
        assertThat(answerQuery.getSqlSegment()).contains("answer_status", "EXISTS", "recovery_run.answer_id = qa_answer.id", "ORDER BY id ASC", "LIMIT 50 FOR UPDATE");
        assertThat(answerQuery.getParamNameValuePairs().values())
                .contains("GENERATING", "RUNNING", LocalDateTime.ofInstant(CUTOFF, ZoneId.systemDefault()));
        verify(runMapper).selectList(runQueryCaptor.capture());
        assertThat(runQueryCaptor.getValue().getSqlSegment()).contains("answer_id", "status", "started_at", "ORDER BY id ASC", "FOR UPDATE");
        assertThat(runQueryCaptor.getValue().getParamNameValuePairs().values())
                .contains(7L, "RUNNING", LocalDateTime.ofInstant(CUTOFF, ZoneId.systemDefault()));
        assertThat(transactionManager.commits).hasSize(2);
    }

    @ParameterizedTest
    @EnumSource(ZeroWrite.class)
    void rollsBackRecoveryBatchWhenAnyTerminalUpdateAffectsNoRows(ZeroWrite zeroWrite) {
        QaAnswer stale = answer(7L, "GENERATING");
        when(answerMapper.selectList(any())).thenReturn(List.of(stale));
        when(runMapper.selectList(any())).thenReturn(List.of(run(8L, 7L, "RUNNING")));
        zeroWrite.stubZero(this);

        assertThatThrownBy(() -> service.failStale(CUTOFF))
                .isInstanceOf(IllegalStateException.class).hasMessage("QA terminal persistence failed");
        assertThat(transactionManager.commits).isEmpty();
        assertThat(transactionManager.rollbacks).hasSize(1);
    }

    @Test
    void leavesTerminalAnswersUnchanged() {
        QaAnswer terminal = answer(7L, "COMPLETED");
        when(answerMapper.selectList(any())).thenReturn(List.of(terminal));

        int recovered = service.failStale(CUTOFF);

        assertThat(recovered).isZero();
        verify(answerMapper, never()).update(isNull(), any());
        verify(runMapper, never()).update(isNull(), any());
        verify(runMapper, never()).selectList(any());
    }

    @Test
    void marksRecoveryEntryPointAsNonTransactionalAroundItsPerBatchTransactions() throws Exception {
        Transactional annotation = QaGenerationRecoveryService.class.getMethod("failStale", Instant.class)
                .getAnnotation(Transactional.class);
        assertThat(annotation).isNotNull();
        assertThat(annotation.propagation()).isEqualTo(Propagation.NOT_SUPPORTED);
    }

    private QaAnswer answer(long id, String status) {
        QaAnswer answer = new QaAnswer();
        answer.setId(id);
        answer.setAnswerStatus(status);
        return answer;
    }

    private AiGenerationRun run(long id, long answerId, String status) {
        AiGenerationRun run = new AiGenerationRun();
        run.setId(id);
        run.setAnswerId(answerId);
        run.setStatus(status);
        return run;
    }

    private enum ZeroWrite {
        ANSWER { @Override void stubZero(QaGenerationRecoveryServiceTest test) { when(test.answerMapper.update(isNull(), any())).thenReturn(0); } },
        RUN { @Override void stubZero(QaGenerationRecoveryServiceTest test) { when(test.runMapper.update(isNull(), any())).thenReturn(0); } };
        abstract void stubZero(QaGenerationRecoveryServiceTest test);
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<TransactionStatus> commits = new ArrayList<>();
        private final List<TransactionStatus> rollbacks = new ArrayList<>();
        @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
        @Override public void commit(TransactionStatus status) { commits.add(status); }
        @Override public void rollback(TransactionStatus status) { rollbacks.add(status); }
    }
}