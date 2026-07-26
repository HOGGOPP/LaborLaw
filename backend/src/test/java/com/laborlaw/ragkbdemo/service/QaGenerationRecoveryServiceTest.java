package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QaGenerationRecoveryServiceTest {
    @Mock private QaAnswerMapper answerMapper;
    @Mock private AiGenerationRunMapper runMapper;
    @Captor private ArgumentCaptor<QaAnswer> answerCaptor;
    @Captor private ArgumentCaptor<AiGenerationRun> runCaptor;
    @Captor private ArgumentCaptor<QueryWrapper<QaAnswer>> answerQueryCaptor;
    private RecordingTransactionManager transactionManager;
    private QaGenerationRecoveryService service;

    @BeforeEach
    void setUp() {
        transactionManager = new RecordingTransactionManager();
        service = new QaGenerationRecoveryService(new TransactionTemplate(transactionManager), answerMapper, runMapper);
    }

    @Test
    void failsOnlyLockedGeneratingAnswersWithAnOlderRunningRun() {
        QaAnswer stale = answer(7L, "GENERATING");
        AiGenerationRun running = run(8L, 7L, "RUNNING");
        when(answerMapper.selectList(any())).thenReturn(List.of(stale), List.of());
        when(runMapper.selectOne(any())).thenReturn(running);

        int recovered = service.failStale(Instant.parse("2026-07-26T00:00:00Z"));

        assertThat(recovered).isEqualTo(1);
        verify(answerMapper).updateById(answerCaptor.capture());
        assertThat(answerCaptor.getValue().getAnswerStatus()).isEqualTo("FAILED");
        assertThat(answerCaptor.getValue().getCompletedAt()).isNotNull();
        assertThat(answerCaptor.getValue().getDisclaimerText()).isEqualTo(StructuredLegalAnswer.FIXED_DISCLAIMER);
        assertThat(answerCaptor.getValue().getActionSteps()).isEqualTo("[]");
        verify(runMapper).updateById(runCaptor.capture());
        assertThat(runCaptor.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(runCaptor.getValue().getErrorCode()).isEqualTo("QA_GENERATION_STALE");
        assertThat(runCaptor.getValue().getErrorMessage()).isNotBlank();
        assertThat(runCaptor.getValue().getFinishedAt()).isNotNull();
        verify(answerMapper, org.mockito.Mockito.times(2)).selectList(answerQueryCaptor.capture());
        assertThat(answerQueryCaptor.getAllValues().get(0).getSqlSegment())
                .contains("answer_status", "EXISTS", "ai_generation_run", "started_at", "FOR UPDATE");
        assertThat(answerQueryCaptor.getAllValues().get(0).getParamNameValuePairs().values())
                .contains("RUNNING", LocalDateTime.ofInstant(Instant.parse("2026-07-26T00:00:00Z"), ZoneId.systemDefault()));
        assertThat(transactionManager.commits).hasSize(2);
    }

    @Test
    void leavesTerminalAnswersAndNonRunningOrFreshRunsUnchanged() {
        QaAnswer terminal = answer(7L, "COMPLETED");
        when(answerMapper.selectList(any())).thenReturn(List.of(terminal));

        int recovered = service.failStale(Instant.parse("2026-07-26T00:00:00Z"));

        assertThat(recovered).isZero();
        verify(answerMapper, never()).updateById(any(QaAnswer.class));
        verify(runMapper, never()).updateById(any(AiGenerationRun.class));
        verify(runMapper, never()).selectOne(any());
        assertThat(transactionManager.commits).hasSize(1);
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

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private final List<TransactionStatus> commits = new ArrayList<>();
        @Override public TransactionStatus getTransaction(TransactionDefinition definition) { return new SimpleTransactionStatus(); }
        @Override public void commit(TransactionStatus status) { commits.add(status); }
        @Override public void rollback(TransactionStatus status) { }
    }
}
