package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
public class QaGenerationRecoveryService {
    static final String STALE_CODE = "QA_GENERATION_STALE";
    static final String STALE_MESSAGE = "The generation did not finish before the recovery deadline.";
    private static final int BATCH_SIZE = 50;

    private final TransactionTemplate transactionTemplate;
    private final QaAnswerMapper answerMapper;
    private final AiGenerationRunMapper runMapper;

    public QaGenerationRecoveryService(TransactionTemplate transactionTemplate, QaAnswerMapper answerMapper,
            AiGenerationRunMapper runMapper) {
        if (transactionTemplate == null || answerMapper == null || runMapper == null) {
            throw new IllegalArgumentException("recovery dependencies must not be null");
        }
        this.transactionTemplate = transactionTemplate;
        this.answerMapper = answerMapper;
        this.runMapper = runMapper;
    }

    /** Explicitly invoked by an operator; each bounded batch owns its own short transaction. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public int failStale(Instant cutoff) {
        if (cutoff == null) throw new IllegalArgumentException("cutoff must not be null");
        int recovered = 0;
        while (true) {
            Integer batch = transactionTemplate.execute(status -> failOneBatch(cutoff));
            if (batch == null || batch == 0) return recovered;
            recovered += batch;
        }
    }

    private void requireOne(int affectedRows) {
        if (affectedRows != 1) throw new IllegalStateException("QA terminal persistence failed");
    }

    private int failOneBatch(Instant cutoff) {
        LocalDateTime cutoffTime = LocalDateTime.ofInstant(cutoff, ZoneId.systemDefault());
        List<QaAnswer> generating = answerMapper.selectList(new QueryWrapper<QaAnswer>()
                .eq("answer_status", "GENERATING")
                .apply("EXISTS (SELECT 1 FROM ai_generation_run recovery_run "
                        + "WHERE recovery_run.answer_id = qa_answer.id AND recovery_run.status = {0} "
                        + "AND recovery_run.started_at < {1})", "RUNNING", cutoffTime)
                .orderByAsc("id")
                .last("LIMIT " + BATCH_SIZE + " FOR UPDATE"));
        int recovered = 0;
        for (QaAnswer answer : generating == null ? List.<QaAnswer>of() : generating) {
            if (answer == null || answer.getId() == null || !"GENERATING".equals(answer.getAnswerStatus())) continue;
            List<AiGenerationRun> staleRuns = runMapper.selectList(new QueryWrapper<AiGenerationRun>()
                    .eq("answer_id", answer.getId())
                    .eq("status", "RUNNING")
                    .lt("started_at", cutoffTime)
                    .orderByAsc("id")
                    .last("FOR UPDATE"));
            if (staleRuns == null || staleRuns.isEmpty()) continue;
            LocalDateTime finishedAt = LocalDateTime.now();
            answer.setAnswerStatus("FAILED");
            answer.setConclusionSummary(STALE_MESSAGE);
            answer.setActionSteps("[]");
            answer.setEvidenceChecklist("[]");
            answer.setCautions("[]");
            answer.setDisclaimerText(StructuredLegalAnswer.FIXED_DISCLAIMER);
            answer.setRefusalCode(STALE_CODE);
            answer.setCompletedAt(finishedAt);
            requireOne(answerMapper.updateById(answer));
            for (AiGenerationRun run : staleRuns) {
                if (run == null || run.getId() == null) {
                    throw new IllegalStateException("QA terminal persistence failed");
                }
                run.setStatus("FAILED");
                run.setErrorCode(STALE_CODE);
                run.setErrorMessage(STALE_MESSAGE);
                run.setFinishedAt(finishedAt);
                requireOne(runMapper.updateById(run));
            }
            recovered++;
        }
        return recovered;
    }
}
