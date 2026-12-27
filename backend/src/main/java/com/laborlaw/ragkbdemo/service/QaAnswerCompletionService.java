package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCitation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class QaAnswerCompletionService {
    static final String INSUFFICIENT_MESSAGE = "现有法律依据不足，暂时无法形成可靠回答。请补充关键信息后重新提问。";
    static final String REFUSED_MESSAGE = "我不能协助伪造、篡改证据或实施其他违法行为。你可以改问如何整理真实材料或依法维权。";
    static final String FAILED_MESSAGE = "The answer could not be completed safely.";
    private static final String PERSISTENCE_FAILURE = "QA terminal persistence failed";

    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final QaMessageMapper messageMapper;
    private final QaAnswerMapper answerMapper;
    private final QaAnswerClaimMapper claimMapper;
    private final QaAnswerCitationMapper citationMapper;
    private final AiGenerationRunMapper runMapper;
    private final AgentTraceCodec traceCodec;

    public QaAnswerCompletionService(TransactionTemplate transactionTemplate, ObjectMapper objectMapper,
            QaMessageMapper messageMapper, QaAnswerMapper answerMapper, QaAnswerClaimMapper claimMapper,
            QaAnswerCitationMapper citationMapper, AiGenerationRunMapper runMapper) {
        this.transactionTemplate = require(transactionTemplate, "transactionTemplate");
        this.objectMapper = require(objectMapper, "objectMapper");
        this.messageMapper = require(messageMapper, "messageMapper");
        this.answerMapper = require(answerMapper, "answerMapper");
        this.claimMapper = require(claimMapper, "claimMapper");
        this.citationMapper = require(citationMapper, "citationMapper");
        this.runMapper = require(runMapper, "runMapper");
        this.traceCodec = new AgentTraceCodec(this.objectMapper);
    }

    @Transactional
    public QaAskResult complete(QaAskPreparation preparation, StructuredLegalAnswer answer,
            EvidenceContext evidenceContext, ChatGenerationResponse response, Duration elapsed) {
        return complete(preparation, answer, evidenceContext, response, elapsed, null);
    }

    @Transactional
    public QaAskResult complete(QaAskPreparation preparation, StructuredLegalAnswer answer,
            EvidenceContext evidenceContext, ChatGenerationResponse response, Duration elapsed,
            AgentTrace agentTrace) {
        return inTransaction(() -> completeInTransaction(
                preparation, answer, evidenceContext, response, elapsed, agentTrace));
    }

    @Transactional
    public QaAskResult insufficient(QaAskPreparation preparation) {
        return insufficient(preparation, null);
    }

    @Transactional
    public QaAskResult insufficient(QaAskPreparation preparation, AgentTrace agentTrace) {
        return inTransaction(() -> fixedTerminal(preparation, QaAnswerStatus.INSUFFICIENT,
                INSUFFICIENT_MESSAGE, null, null, agentTrace));
    }

    @Transactional
    public QaAskResult refused(QaAskPreparation preparation, String refusalCode) {
        return inTransaction(() -> fixedTerminal(preparation, QaAnswerStatus.REFUSED,
                REFUSED_MESSAGE, safeRefusalCode(refusalCode), null, null));
    }

    @Transactional
    public QaAskResult fail(QaAskPreparation preparation, QaAskDiagnostic diagnostic, int httpStatus) {
        if (httpStatus < 400 || httpStatus > 599) throw new IllegalArgumentException("invalid QA failure status");
        if (diagnostic == null) throw new IllegalArgumentException("diagnostic must not be null");
        return inTransaction(() -> fixedTerminal(preparation, QaAnswerStatus.FAILED,
                diagnostic.publicMessage(), null, diagnostic, null));
    }

    private QaAskResult completeInTransaction(QaAskPreparation preparation, StructuredLegalAnswer structured,
            EvidenceContext context, ChatGenerationResponse response, Duration elapsed, AgentTrace agentTrace) {
        require(preparation, "preparation");
        require(structured, "structured");
        require(context, "evidenceContext");
        require(response, "response");
        LocalDateTime finishedAt = LocalDateTime.now();
        Map<EvidenceKey, EvidenceContext.Block> trustedEvidence;
        String agentTraceJson = null;
        try {
            trustedEvidence = trustedEvidence(context);
            validateGroundedCompletion(structured, trustedEvidence);
            if (agentTrace != null) {
                List<Integer> plannedCitationNos = new ArrayList<>();
                for (StructuredLegalAnswer.Claim claim : structured.claims()) {
                    Set<EvidenceKey> seen = new LinkedHashSet<>();
                    for (RagRetrievalHit submittedHit : claim.citations()) {
                        EvidenceKey key = EvidenceKey.of(submittedHit);
                        if (!seen.add(key)) continue;
                        EvidenceContext.Block block = trustedEvidence.get(key);
                        if (block == null) throw new IllegalArgumentException("citation is not in trusted evidence context");
                        plannedCitationNos.add(block.citationNo());
                    }
                }
                agentTrace.validateCitations(plannedCitationNos);
                agentTraceJson = traceCodec.encode(agentTrace);
            }
        } catch (RuntimeException ignored) {
            throw persistenceFailure();
        }
        List<QaAskCitation> resultCitations = new ArrayList<>();
        int deterministicClaims = 0;
        int supportedDeterministicClaims = 0;

        for (StructuredLegalAnswer.Claim claim : structured.claims()) {
            QaAnswerClaim persistedClaim = new QaAnswerClaim();
            persistedClaim.setAnswerId(preparation.answerInternalId());
            persistedClaim.setClaimNo(claim.claimNo());
            persistedClaim.setClaimType(claim.claimType().name());
            persistedClaim.setClaimText(claim.claimText());
            persistedClaim.setSupportStatus("SUPPORTED");
            persistedClaim.setSortOrder(claim.claimNo());
            requireOne(claimMapper.insert(persistedClaim));
            requireId(persistedClaim.getId(), "claim id");

            boolean deterministic = claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION
                    || claim.claimType() == StructuredLegalAnswer.ClaimType.LEGAL_BASIS;
            if (deterministic) deterministicClaims++;
            Set<EvidenceKey> cited = new LinkedHashSet<>();
            for (RagRetrievalHit submittedHit : claim.citations()) {
                EvidenceKey key = EvidenceKey.of(submittedHit);
                if (!cited.add(key)) continue;
                EvidenceContext.Block block = trustedEvidence.get(key);
                if (block == null) throw new IllegalArgumentException("citation is not in trusted evidence context");
                RagRetrievalHit trustedHit = block.hit();
                requireOne(citationMapper.insert(citation(persistedClaim.getId(), block.citationNo(), trustedHit)));
                resultCitations.add(resultCitation(block.citationNo(), trustedHit));
            }
            if (deterministic && !cited.isEmpty()) supportedDeterministicClaims++;
        }

        updateAssistant(preparation.assistantMessageId(), renderAssistant(structured));
        QaAnswer persistedAnswer = terminalAnswer(preparation.answerInternalId(), QaAnswerStatus.COMPLETED,
                structured.conclusionSummary(), null, structured.actionSteps(), structured.evidenceChecklist(),
                structured.cautions(), coverage(supportedDeterministicClaims, deterministicClaims),
                agentTraceJson, finishedAt);
        updateTerminalAnswer(persistedAnswer);
        updateSuccessfulRun(preparation.generationRunId(), context, response, elapsed, finishedAt);
        return new QaAskResult(preparation.sessionId(), preparation.issuedSessionToken(), preparation.answerId(),
                QaAnswerStatus.COMPLETED, structured.conclusionSummary(), structured.actionSteps(),
                structured.evidenceChecklist(), structured.cautions(), StructuredLegalAnswer.FIXED_DISCLAIMER,
                resultCitations, false, null, agentTrace);
    }

    private QaAskResult fixedTerminal(QaAskPreparation preparation, QaAnswerStatus status, String message,
            String refusalCode, QaAskDiagnostic diagnostic, AgentTrace agentTrace) {
        require(preparation, "preparation");
        String agentTraceJson = null;
        if (agentTrace != null) {
            if (agentTrace.partial() && status != QaAnswerStatus.COMPLETED) {
                throw new IllegalArgumentException("partial answers require COMPLETED");
            }
            agentTrace.validateCitations(List.of());
            agentTraceJson = traceCodec.encode(agentTrace);
        }
        LocalDateTime finishedAt = LocalDateTime.now();
        updateAssistant(preparation.assistantMessageId(), message + "\n\n" + StructuredLegalAnswer.FIXED_DISCLAIMER);
        QaAnswer answer = terminalAnswer(preparation.answerInternalId(), status, message, refusalCode,
                List.of(), List.of(), List.of(), null, agentTraceJson, finishedAt);
        updateTerminalAnswer(answer);
        AiGenerationRun run = new AiGenerationRun();
        run.setId(preparation.generationRunId());
        run.setStatus(status == QaAnswerStatus.FAILED ? "FAILED" : "SUCCEEDED");
        run.setFinishedAt(finishedAt);
        if (diagnostic != null) {
            run.setErrorCode(diagnostic.name());
            run.setErrorMessage(FAILED_MESSAGE);
        }
        updateTerminalRun(run);
        return new QaAskResult(preparation.sessionId(), preparation.issuedSessionToken(), preparation.answerId(), status,
                message, List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER, List.of(),
                diagnostic != null, diagnostic == null ? null : diagnostic.name(), agentTrace);
    }

    private QaAnswerCitation citation(long claimId, int citationNo, RagRetrievalHit hit) {
        QaAnswerCitation citation = new QaAnswerCitation();
        citation.setClaimId(claimId);
        citation.setCitationNo(citationNo);
        citation.setRetrievalRank(citationNo);
        citation.setDocumentVersionId(hit.documentVersionId());
        citation.setChunkRefId(hit.chunkRefId());
        citation.setSourceTitleSnapshot(hit.sourceTitle());
        citation.setSourceLabelSnapshot(hit.sourceLabel());
        citation.setSectionSnapshot(hit.section());
        citation.setArticleNoSnapshot(hit.articleNo());
        citation.setSourceUrlSnapshot(hit.sourceUrl());
        citation.setQuoteSnapshot(hit.quote());
        citation.setRelevanceScore(BigDecimal.valueOf(hit.score()));
        return citation;
    }

    private QaAskCitation resultCitation(int citationNo, RagRetrievalHit hit) {
        return new QaAskCitation(citationNo, hit.chunkRefId(), hit.documentVersionId(), hit.sourceTitle(),
                hit.sourceLabel(), hit.section(), hit.articleNo(), hit.quote(), hit.sourceUrl(),
                BigDecimal.valueOf(hit.score()));
    }

    private void updateSuccessfulRun(long runId, EvidenceContext context, ChatGenerationResponse response,
            Duration elapsed, LocalDateTime finishedAt) {
        AiGenerationRun run = new AiGenerationRun();
        run.setId(runId);
        run.setStatus("SUCCEEDED");
        run.setModelProvider("OPENAI_COMPATIBLE");
        run.setModelName(safeModelName(response.modelName()));
        run.setRetrievedChunkCount(context.blocks().size());
        run.setInputTokens(Math.max(0, response.inputTokens()));
        run.setOutputTokens(Math.max(0, response.outputTokens()));
        run.setLatencyMs(safeMillis(elapsed));
        run.setRetrievalTrace(json(context.blocks().stream().map(block -> Map.of(
                "chunkRefId", block.hit().chunkRefId(), "documentVersionId", block.hit().documentVersionId(),
                "rank", block.citationNo(), "score", block.hit().score())).toList()));
        run.setFinishedAt(finishedAt);
        updateTerminalRun(run);
    }

    private QaAnswer terminalAnswer(long answerId, QaAnswerStatus status, String conclusion, String refusalCode,
            List<String> actionSteps, List<String> evidenceChecklist, List<String> cautions,
            BigDecimal coverage, String agentTraceJson, LocalDateTime finishedAt) {
        QaAnswer answer = new QaAnswer();
        answer.setId(answerId);
        answer.setAnswerStatus(status.name());
        answer.setConclusionSummary(conclusion);
        answer.setActionSteps(json(actionSteps));
        answer.setEvidenceChecklist(json(evidenceChecklist));
        answer.setCautions(json(cautions));
        answer.setRefusalCode(refusalCode);
        answer.setDisclaimerText(StructuredLegalAnswer.FIXED_DISCLAIMER);
        answer.setCitationCoverage(coverage);
        answer.setAgentTrace(agentTraceJson);
        answer.setCompletedAt(finishedAt);
        return answer;
    }

    private void updateTerminalAnswer(QaAnswer answer) {
        UpdateWrapper<QaAnswer> update = new UpdateWrapper<QaAnswer>()
                .eq("id", answer.getId()).eq("answer_status", "GENERATING")
                .set("answer_status", answer.getAnswerStatus())
                .set("conclusion_summary", answer.getConclusionSummary())
                .set("action_steps", answer.getActionSteps())
                .set("evidence_checklist", answer.getEvidenceChecklist())
                .set("cautions", answer.getCautions())
                .set("refusal_code", answer.getRefusalCode())
                .set("disclaimer_text", answer.getDisclaimerText())
                .set("citation_coverage", answer.getCitationCoverage())
                .set("agent_trace", answer.getAgentTrace())
                .set("completed_at", answer.getCompletedAt());
        requireOne(answerMapper.update(null, update));
    }

    private void updateTerminalRun(AiGenerationRun run) {
        UpdateWrapper<AiGenerationRun> update = new UpdateWrapper<AiGenerationRun>()
                .eq("id", run.getId()).eq("status", "RUNNING")
                .set("status", run.getStatus())
                .set("retrieval_trace", run.getRetrievalTrace())
                .set("retrieved_chunk_count", number(run.getRetrievedChunkCount()))
                .set("input_tokens", number(run.getInputTokens()))
                .set("output_tokens", number(run.getOutputTokens()))
                .set("latency_ms", number(run.getLatencyMs()))
                .set("finished_at", run.getFinishedAt())
                .set("error_code", run.getErrorCode())
                .set("error_message", run.getErrorMessage());
        if (run.getModelProvider() != null) update.set("model_provider", run.getModelProvider());
        if (run.getModelName() != null) update.set("model_name", run.getModelName());
        requireOne(runMapper.update(null, update));
    }

    private int number(Integer value) { return value == null ? 0 : value; }    private Map<EvidenceKey, EvidenceContext.Block> trustedEvidence(EvidenceContext context) {
        Map<EvidenceKey, EvidenceContext.Block> trusted = new LinkedHashMap<>();
        for (EvidenceContext.Block block : context.blocks()) {
            EvidenceContext.Block previous = trusted.putIfAbsent(EvidenceKey.of(block.hit()), block);
            if (previous != null) throw new IllegalArgumentException("trusted evidence must be unique");
        }
        return trusted;
    }

    private void validateGroundedCompletion(StructuredLegalAnswer structured,
            Map<EvidenceKey, EvidenceContext.Block> trustedEvidence) {
        boolean hasConclusion = false;
        for (StructuredLegalAnswer.Claim claim : structured.claims()) {
            if (claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION) {
                hasConclusion = true;
                if (claim.citations().isEmpty()) throw persistenceFailure();
            }
            for (RagRetrievalHit citation : claim.citations()) {
                if (!trustedEvidence.containsKey(EvidenceKey.of(citation))) throw persistenceFailure();
            }
        }
        if (!hasConclusion) throw persistenceFailure();
    }

    private IllegalStateException persistenceFailure() {
        return new IllegalStateException(PERSISTENCE_FAILURE);
    }
    private String renderAssistant(StructuredLegalAnswer answer) {
        StringBuilder content = new StringBuilder(answer.conclusionSummary());
        appendList(content, "Action steps", answer.actionSteps());
        appendList(content, "Evidence checklist", answer.evidenceChecklist());
        appendList(content, "Cautions", answer.cautions());
        return content.append("\n\n").append(StructuredLegalAnswer.FIXED_DISCLAIMER).toString();
    }

    private void appendList(StringBuilder content, String heading, List<String> values) {
        if (values == null || values.isEmpty()) return;
        content.append("\n\n").append(heading).append(':');
        for (String value : values) content.append("\n- ").append(value);
    }

    private void updateAssistant(long messageId, String content) {
        QaMessage message = new QaMessage();
        message.setId(messageId);
        message.setContentRedacted(content);
        requireOne(messageMapper.updateById(message));
    }

    private BigDecimal coverage(int supported, int deterministic) {
        if (deterministic == 0) return BigDecimal.ZERO.setScale(2);
        return BigDecimal.valueOf(supported).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(deterministic), 2, RoundingMode.HALF_UP);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(PERSISTENCE_FAILURE);
        }
    }

    private int safeMillis(Duration elapsed) {
        if (elapsed == null || elapsed.isNegative()) return 0;
        return elapsed.toMillis() > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) elapsed.toMillis();
    }

    private String safeModelName(String modelName) {
        if (modelName == null || modelName.isBlank()) return "UNKNOWN";
        return modelName.strip().substring(0, Math.min(128, modelName.strip().length()));
    }

    private String safeRefusalCode(String refusalCode) {
        if (refusalCode != null && refusalCode.matches("[A-Z_]{1,32}")) return refusalCode;
        return "REFUSED";
    }

    private <T> T inTransaction(java.util.concurrent.Callable<T> callback) {
        T result = transactionTemplate.execute(status -> {
            try {
                return callback.call();
            } catch (RuntimeException exception) {
                throw exception;
            } catch (Exception exception) {
                throw new IllegalStateException(PERSISTENCE_FAILURE);
            }
        });
        if (result == null) throw new IllegalStateException(PERSISTENCE_FAILURE);
        return result;
    }

    private void requireOne(int affectedRows) {
        if (affectedRows != 1) throw new IllegalStateException(PERSISTENCE_FAILURE);
    }

    private void requireId(Long id, String name) {
        if (id == null || id <= 0) throw new IllegalStateException(PERSISTENCE_FAILURE);
    }

    private static <T> T require(T value, String name) {
        if (value == null) throw new IllegalArgumentException(name + " must not be null");
        return value;
    }

    private record EvidenceKey(long chunkRefId, long documentVersionId) {
        private static EvidenceKey of(RagRetrievalHit hit) {
            if (hit == null || hit.chunkRefId() == null || hit.documentVersionId() == null
                    || hit.chunkRefId() <= 0 || hit.documentVersionId() <= 0) {
                throw new IllegalArgumentException("citation must have positive trusted identifiers");
            }
            return new EvidenceKey(hit.chunkRefId(), hit.documentVersionId());
        }
    }
}
