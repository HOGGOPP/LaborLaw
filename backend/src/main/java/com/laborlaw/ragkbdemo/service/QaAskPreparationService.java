package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCitation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class QaAskPreparationService {
    private static final String PROMPT_CODE = "LABOR_LAW_QA";
    private static final String CONFIGURATION_UNAVAILABLE = "QA generation configuration is unavailable";
    private static final String PERSISTED_STATE_UNAVAILABLE = "QA persisted state is unavailable";

    private final TransactionTemplate transactionTemplate;
    private final QaSessionMapper sessionMapper;
    private final QaMessageMapper messageMapper;
    private final QaAnswerMapper answerMapper;
    private final QaAnswerClaimMapper claimMapper;
    private final QaAnswerCitationMapper citationMapper;
    private final AiGenerationRunMapper generationRunMapper;
    private final AiPromptMapper promptMapper;
    private final AiPromptVersionMapper promptVersionMapper;
    private final SessionTokenService tokenService;
    private final QaSessionAccessVerifier sessionAccessVerifier;
    private final QuestionRedactor questionRedactor;
    private final PublicIdGenerator publicIdGenerator;
    private final ObjectMapper objectMapper;
    private final QaAskProperties properties;
    private final AgentTraceCodec traceCodec;
    private final ContinuationVerifier continuationVerifier;

    public QaAskPreparationService(
            TransactionTemplate transactionTemplate,
            QaSessionMapper sessionMapper,
            QaMessageMapper messageMapper,
            QaAnswerMapper answerMapper,
            QaAnswerClaimMapper claimMapper,
            QaAnswerCitationMapper citationMapper,
            AiGenerationRunMapper generationRunMapper,
            AiPromptMapper promptMapper,
            AiPromptVersionMapper promptVersionMapper,
            SessionTokenService tokenService,
            QaSessionAccessVerifier sessionAccessVerifier,
            QuestionRedactor questionRedactor,
            PublicIdGenerator publicIdGenerator,
            ObjectMapper objectMapper,
            QaAskProperties properties) {
        this.transactionTemplate = transactionTemplate;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.answerMapper = answerMapper;
        this.claimMapper = claimMapper;
        this.citationMapper = citationMapper;
        this.generationRunMapper = generationRunMapper;
        this.promptMapper = promptMapper;
        this.promptVersionMapper = promptVersionMapper;
        this.tokenService = tokenService;
        this.sessionAccessVerifier = sessionAccessVerifier;
        this.questionRedactor = questionRedactor;
        this.publicIdGenerator = publicIdGenerator;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.traceCodec = new AgentTraceCodec(objectMapper);
        this.continuationVerifier = new ContinuationVerifier(answerMapper, this.traceCodec);
    }

    public QaAskPreparation prepare(QaAskCommand command) {
        for (int attempt = 1; attempt <= properties.getSequenceRetries(); attempt++) {
            try {
                QaAskPreparation preparation = transactionTemplate.execute(status -> prepareOnce(command));
                if (preparation == null) {
                    throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
                }
                return preparation;
            } catch (DuplicateKeyException exception) {
                if (!isSequenceConflict(exception) || attempt == properties.getSequenceRetries()) {
                    throw exception;
                }
            }
        }
        throw new IllegalStateException("Unreachable QA preparation retry state");
    }

    private QaAskPreparation prepareOnce(QaAskCommand command) {
        if (command.sessionId() == null) {
            PromptConfiguration prompt = currentPrompt();
            return prepareNewSession(command, prompt);
        }
        return prepareExistingSession(command);
    }

    private QaAskPreparation prepareNewSession(QaAskCommand command, PromptConfiguration prompt) {
        SessionTokenService.SessionToken issued = tokenService.issue();
        if (issued == null || issued.rawToken() == null || issued.sha256() == null) {
            throw new ApiOperationException(503, CONFIGURATION_UNAVAILABLE);
        }
        LocalDateTime now = LocalDateTime.now();
        QaSession session = new QaSession();
        session.setPublicId(publicIdGenerator.nextId());
        session.setAccountId(null);
        session.setAccessTokenHash(issued.sha256());
        session.setSourceChannel("WEB");
        session.setStatus("ACTIVE");
        session.setLastActiveAt(now);
        session.setExpiresAt(now.plusDays(properties.getSessionDays()));
        sessionMapper.insert(session);
        requireId(session.getId());
        return createPreparation(command, session, issued.rawToken(), prompt, now);
    }

    private QaAskPreparation prepareExistingSession(QaAskCommand command) {
        QaSession session = sessionMapper.selectByPublicIdForUpdate(command.sessionId());
        LocalDateTime now = LocalDateTime.now();
        sessionAccessVerifier.verify(session, command.sessionToken(), now);
        QaMessage existingQuestion = messageMapper.selectIdempotentQuestion(
                session.getId(), command.clientRequestId());
        if (existingQuestion != null) {
            session.setLastActiveAt(now);
            sessionMapper.updateById(session);
            return existingPreparation(session, existingQuestion,
                    command.supportsAgentTrace(), command.continuation());
        }
        if (command.continuation() != null) {
            continuationVerifier.verify(session, command.continuation(), now);
        }
        return createPreparation(command, session, null, currentPrompt(), now);
    }

    private QaAskPreparation createPreparation(
            QaAskCommand command,
            QaSession session,
            String issuedToken,
            PromptConfiguration prompt,
            LocalDateTime now) {
        int maxSequence = messageMapper.selectMaxSequence(session.getId());
        String redactedQuestion = questionRedactor.redact(command.question());
        if (redactedQuestion == null || redactedQuestion.isBlank()) {
            throw new ApiOperationException(400, "Question is unavailable after redaction");
        }

        QaMessage question = new QaMessage();
        question.setSessionId(session.getId());
        question.setSeqNo(maxSequence + 1);
        question.setClientRequestId(command.clientRequestId());
        question.setRole("USER");
        question.setContentRedacted(redactedQuestion);
        question.setPiiDetected(!redactedQuestion.equals(command.question()));
        messageMapper.insert(question);
        requireId(question.getId());

        QaMessage assistant = new QaMessage();
        assistant.setSessionId(session.getId());
        assistant.setSeqNo(maxSequence + 2);
        assistant.setRole("ASSISTANT");
        assistant.setContentRedacted("");
        assistant.setPiiDetected(false);
        messageMapper.insert(assistant);
        requireId(assistant.getId());

        QaAnswer answer = new QaAnswer();
        answer.setPublicId(publicIdGenerator.nextId());
        answer.setMessageId(assistant.getId());
        answer.setQuestionMessageId(question.getId());
        answer.setAnswerStatus("GENERATING");
        answerMapper.insert(answer);
        requireId(answer.getId());

        AiGenerationRun run = new AiGenerationRun();
        run.setRunKey(publicIdGenerator.nextId());
        run.setSessionId(session.getId());
        run.setQuestionMessageId(question.getId());
        run.setAnswerId(answer.getId());
        run.setPromptVersionId(prompt.version().getId());
        run.setModelProvider("PENDING");
        run.setModelName("PENDING");
        run.setStatus("RUNNING");
        run.setRetrievedChunkCount(0);
        run.setInputTokens(0);
        run.setOutputTokens(0);
        run.setLatencyMs(0);
        run.setStartedAt(now);
        generationRunMapper.insert(run);
        requireId(run.getId());

        session.setLastActiveAt(now);
        sessionMapper.updateById(session);

        return new QaAskPreparation(
                session.getId(), session.getPublicId(), issuedToken,
                question.getId(), assistant.getId(), answer.getId(), answer.getPublicId(),
                run.getId(), prompt.version().getId(), prompt.version().getTemplateText(),
                redactedQuestion, QaAskPreparation.Disposition.NEW, null,
                command.supportsAgentTrace(), command.continuation());
    }

    private QaAskPreparation existingPreparation(
            QaSession session,
            QaMessage question,
            boolean supportsAgentTrace,
            Continuation continuation) {
        QaAnswer answer = answerMapper.selectOne(new LambdaQueryWrapper<QaAnswer>()
                .eq(QaAnswer::getQuestionMessageId, question.getId())
                .last("LIMIT 1"));
        if (answer == null || answer.getMessageId() == null) {
            throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
        }
        QaMessage assistant = messageMapper.selectById(answer.getMessageId());
        AiGenerationRun run = generationRunMapper.selectOne(new LambdaQueryWrapper<AiGenerationRun>()
                .eq(AiGenerationRun::getAnswerId, answer.getId())
                .last("LIMIT 1"));
        if (assistant == null || run == null || run.getPromptVersionId() == null) {
            throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
        }
        AiPromptVersion version = promptVersionMapper.selectById(run.getPromptVersionId());
        if (version == null || version.getTemplateText() == null || version.getTemplateText().isBlank()) {
            throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
        }
        QaAnswerStatus status;
        try {
            status = QaAnswerStatus.valueOf(answer.getAnswerStatus());
        } catch (RuntimeException exception) {
            throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
        }
        QaAskPreparation.Disposition disposition = status == QaAnswerStatus.GENERATING
                ? QaAskPreparation.Disposition.GENERATING
                : QaAskPreparation.Disposition.TERMINAL;
        QaAskResult result = restorePersistedResult(session, answer, run, status, supportsAgentTrace);
        return new QaAskPreparation(
                session.getId(), session.getPublicId(), null,
                question.getId(), assistant.getId(), answer.getId(), answer.getPublicId(),
                run.getId(), run.getPromptVersionId(), version.getTemplateText(),
                question.getContentRedacted(), disposition, result,
                supportsAgentTrace, continuation);
    }

    private QaAskResult restorePersistedResult(
            QaSession session,
            QaAnswer answer,
            AiGenerationRun run,
            QaAnswerStatus status,
            boolean supportsAgentTrace) {
        try {
            if (status == QaAnswerStatus.GENERATING) {
                return new QaAskResult(
                        session.getPublicId(), null, answer.getPublicId(), status,
                        null, List.of(), List.of(), List.of(), null, List.of(), false, null, null);
            }
            if (!supportsAgentTrace && status == QaAnswerStatus.COMPLETED) {
                AgentTrace persistedTrace = traceCodec.decode(answer.getAgentTrace());
                if (persistedTrace != null && persistedTrace.partial()) {
                    return new QaAskResult(
                            session.getPublicId(), null, answer.getPublicId(), QaAnswerStatus.INSUFFICIENT,
                            QaAnswerCompletionService.INSUFFICIENT_MESSAGE,
                            List.of(), List.of(), List.of(),
                            com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer.FIXED_DISCLAIMER,
                            List.of(), false, null, null);
                }
            }
            QaAskDiagnostic diagnostic = status == QaAnswerStatus.FAILED
                    ? persistedDiagnostic(run.getErrorCode()) : null;
            List<QaAskCitation> citations = restoreCitations(answer.getId());
            AgentTrace agentTrace = supportsAgentTrace
                    ? traceCodec.decodeForAnswer(
                            answer.getAgentTrace(),
                            status,
                            citations.stream().map(QaAskCitation::citationNo).toList())
                    : null;
            return new QaAskResult(
                    session.getPublicId(), null, answer.getPublicId(), status,
                    answer.getConclusionSummary(), parseStringList(answer.getActionSteps()),
                    parseStringList(answer.getEvidenceChecklist()), parseStringList(answer.getCautions()),
                    answer.getDisclaimerText(), citations, status == QaAnswerStatus.FAILED,
                    diagnostic == null ? null : diagnostic.name(), agentTrace);
        } catch (ApiOperationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw persistedStateUnavailable();
        }
    }

    private QaAskDiagnostic persistedDiagnostic(String raw) {
        try { return raw == null ? QaAskDiagnostic.QA_PERSISTENCE_FAILED : QaAskDiagnostic.valueOf(raw); }
        catch (IllegalArgumentException ignored) { return QaAskDiagnostic.QA_PERSISTENCE_FAILED; }
    }

    private List<String> parseStringList(String persistedJson) {
        if (persistedJson == null || persistedJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(persistedJson);
            if (root == null || !root.isArray()) {
                throw persistedStateUnavailable();
            }
            List<String> values = new ArrayList<>(root.size());
            for (JsonNode value : root) {
                if (!value.isTextual()) {
                    throw persistedStateUnavailable();
                }
                values.add(value.textValue());
            }
            return List.copyOf(values);
        } catch (ApiOperationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw persistedStateUnavailable();
        }
    }

    private List<QaAskCitation> restoreCitations(Long answerId) {
        requireId(answerId);
        List<QaAnswerClaim> claims = claimMapper.selectList(new QueryWrapper<QaAnswerClaim>()
                .eq("answer_id", answerId)
                .orderByAsc("claim_no", "id"));
        if (claims == null || claims.isEmpty()) {
            return List.of();
        }
        List<Long> claimIds = new ArrayList<>(claims.size());
        for (QaAnswerClaim claim : claims) {
            requireId(claim == null ? null : claim.getId());
            claimIds.add(claim.getId());
        }
        Set<Long> allowedClaimIds = new HashSet<>(claimIds);
        List<QaAnswerCitation> persisted = citationMapper.selectList(
                new QueryWrapper<QaAnswerCitation>()
                        .in("claim_id", claimIds)
                        .orderByAsc("citation_no", "id"));
        if (persisted == null) {
            throw persistedStateUnavailable();
        }
        try {
            return persisted.stream()
                    .map(citation -> toCitation(citation, allowedClaimIds))
                    .sorted(Comparator.comparingInt(QaAskCitation::citationNo))
                    .toList();
        } catch (ApiOperationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw persistedStateUnavailable();
        }
    }

    private QaAskCitation toCitation(QaAnswerCitation citation, Set<Long> allowedClaimIds) {
        if (citation == null || citation.getClaimId() == null
                || !allowedClaimIds.contains(citation.getClaimId())
                || citation.getCitationNo() == null) {
            throw persistedStateUnavailable();
        }
        return new QaAskCitation(
                citation.getCitationNo(),
                citation.getChunkRefId() == null ? 0 : citation.getChunkRefId(),
                citation.getDocumentVersionId() == null ? 0 : citation.getDocumentVersionId(),
                citation.getSourceTitleSnapshot(), citation.getSourceLabelSnapshot(),
                citation.getSectionSnapshot(), citation.getArticleNoSnapshot(),
                citation.getQuoteSnapshot(), citation.getSourceUrlSnapshot(),
                citation.getRelevanceScore());
    }

    private ApiOperationException persistedStateUnavailable() {
        return new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
    }
    private PromptConfiguration currentPrompt() {
        AiPrompt prompt = promptMapper.selectOne(new LambdaQueryWrapper<AiPrompt>()
                .eq(AiPrompt::getPromptCode, PROMPT_CODE)
                .last("LIMIT 1"));
        if (prompt == null || !"ACTIVE".equals(prompt.getStatus()) || prompt.getCurrentVersionId() == null) {
            throw new ApiOperationException(503, CONFIGURATION_UNAVAILABLE);
        }
        AiPromptVersion version = promptVersionMapper.selectById(prompt.getCurrentVersionId());
        if (version == null || !prompt.getId().equals(version.getPromptId())
                || !"ACTIVE".equals(version.getStatus())
                || version.getTemplateText() == null || version.getTemplateText().isBlank()) {
            throw new ApiOperationException(503, CONFIGURATION_UNAVAILABLE);
        }
        return new PromptConfiguration(prompt, version);
    }

    private boolean isSequenceConflict(DuplicateKeyException exception) {
        Throwable current = exception;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && message.toLowerCase().contains("uk_session_seq")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void requireId(Long id) {
        if (id == null || id <= 0) {
            throw new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
        }
    }

    private record PromptConfiguration(AiPrompt prompt, AiPromptVersion version) { }
}
