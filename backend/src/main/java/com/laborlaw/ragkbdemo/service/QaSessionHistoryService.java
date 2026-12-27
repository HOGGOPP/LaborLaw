package com.laborlaw.ragkbdemo.service;


import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import com.laborlaw.ragkbdemo.security.QaSessionAccessVerifier;
import com.laborlaw.ragkbdemo.vo.PageVO;
import com.laborlaw.ragkbdemo.vo.QaAskAnswerVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryItemVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryCitationVO;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class QaSessionHistoryService {
    private static final String PERSISTED_STATE_UNAVAILABLE = "QA persisted state is unavailable";

    private final QaSessionMapper sessionMapper;
    private final QaMessageMapper messageMapper;
    private final QaAnswerMapper answerMapper;
    private final QaAnswerClaimMapper claimMapper;
    private final QaAnswerCitationMapper citationMapper;
    private final AiGenerationRunMapper generationRunMapper;
    private final QaSessionAccessVerifier sessionAccessVerifier;
    private final ObjectMapper objectMapper;
    private final AgentTraceCodec traceCodec;

    public QaSessionHistoryService(
            QaSessionMapper sessionMapper,
            QaMessageMapper messageMapper,
            QaAnswerMapper answerMapper,
            QaAnswerClaimMapper claimMapper,
            QaAnswerCitationMapper citationMapper,
            AiGenerationRunMapper generationRunMapper,
            QaSessionAccessVerifier sessionAccessVerifier,
            ObjectMapper objectMapper) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.answerMapper = answerMapper;
        this.claimMapper = claimMapper;
        this.citationMapper = citationMapper;
        this.generationRunMapper = generationRunMapper;
        this.sessionAccessVerifier = sessionAccessVerifier;
        this.objectMapper = objectMapper;
        this.traceCodec = new AgentTraceCodec(objectMapper);
    }

    public PageVO<QaSessionHistoryItemVO> page(
            String publicSessionId, String token, long pageNo, long pageSize) {
        validatePage(pageNo, pageSize);
        QaSession session = sessionMapper.selectOne(new QueryWrapper<QaSession>()
                .eq("public_id", publicSessionId)
                .last("LIMIT 1"));
        sessionAccessVerifier.verify(session, token, LocalDateTime.now());

        Page<QaMessage> messagePage = messageMapper.selectPage(new Page<>(pageNo, pageSize),
                new QueryWrapper<QaMessage>()
                        .eq("session_id", session.getId())
                        .eq("role", "USER")
                        .orderByDesc("seq_no"));
        List<QaMessage> questions = messagePage.getRecords() == null ? List.of() : messagePage.getRecords();
        if (questions.isEmpty()) {
            return pageOf(List.of(), messagePage, pageNo, pageSize);
        }

        List<Long> questionIds = questions.stream().map(QaMessage::getId).toList();
        List<QaAnswer> answers = answerMapper.selectList(new QueryWrapper<QaAnswer>()
                .in("question_message_id", questionIds));
        Map<Long, QaAnswer> answersByQuestionId = new HashMap<>();
        Set<Long> allowedQuestionIds = new HashSet<>(questionIds);
        List<Long> answerIds = new ArrayList<>();
        for (QaAnswer answer : safeList(answers)) {
            if (answer != null && answer.getId() != null && answer.getQuestionMessageId() != null
                    && allowedQuestionIds.contains(answer.getQuestionMessageId())) {
                answersByQuestionId.put(answer.getQuestionMessageId(), answer);
                answerIds.add(answer.getId());
            }
        }
        Map<Long, List<QaSessionHistoryCitationVO>> citationsByAnswerId = citationsByAnswer(answerIds);
        Map<Long, String> diagnosticsByAnswerId = failureDiagnosticsByAnswer(answerIds);
        List<QaSessionHistoryItemVO> records = new ArrayList<>();
        for (QaMessage question : questions) {
            QaAnswer answer = answersByQuestionId.get(question.getId());
            if (answer != null) {
                records.add(toItem(question, answer, citationsByAnswerId.getOrDefault(answer.getId(), List.of()),
                        diagnosticsByAnswerId.get(answer.getId())));
            }
        }
        return pageOf(List.copyOf(records), messagePage, pageNo, pageSize);
    }

    private Map<Long, List<QaSessionHistoryCitationVO>> citationsByAnswer(List<Long> answerIds) {
        if (answerIds.isEmpty()) {
            return Map.of();
        }
        List<QaAnswerClaim> claims = claimMapper.selectList(new QueryWrapper<QaAnswerClaim>()
                .in("answer_id", answerIds)
                .orderByAsc("claim_no", "id"));
        Map<Long, Long> answerIdByClaimId = new HashMap<>();
        List<Long> claimIds = new ArrayList<>();
        for (QaAnswerClaim claim : safeList(claims)) {
            if (claim != null && claim.getId() != null && claim.getAnswerId() != null
                    && answerIds.contains(claim.getAnswerId())) {
                answerIdByClaimId.put(claim.getId(), claim.getAnswerId());
                claimIds.add(claim.getId());
            }
        }
        if (claimIds.isEmpty()) {
            return Map.of();
        }
        Set<Long> allowedClaimIds = new HashSet<>(claimIds);
        List<QaAnswerCitation> citations = citationMapper.selectList(new QueryWrapper<QaAnswerCitation>()
                .in("claim_id", claimIds)
                .orderByAsc("citation_no", "id"));
        Map<Long, List<QaSessionHistoryCitationVO>> result = new HashMap<>();
        for (QaAnswerCitation citation : safeList(citations)) {
            if (citation == null || !allowedClaimIds.contains(citation.getClaimId())) {
                continue;
            }
            Long answerId = answerIdByClaimId.get(citation.getClaimId());
            if (answerId != null) {
                result.computeIfAbsent(answerId, ignored -> new ArrayList<>()).add(toCitation(citation));
            }
        }
        result.replaceAll((ignored, values) -> List.copyOf(values));
        return Map.copyOf(result);
    }

    private Map<Long, String> failureDiagnosticsByAnswer(List<Long> answerIds) {
        if (answerIds.isEmpty()) {
            return Map.of();
        }
        List<AiGenerationRun> runs = generationRunMapper.selectList(new QueryWrapper<AiGenerationRun>()
                .in("answer_id", answerIds)
                .eq("status", "FAILED")
                .orderByDesc("id"));
        Map<Long, String> diagnostics = new HashMap<>();
        for (AiGenerationRun run : safeList(runs)) {
            if (run != null && answerIds.contains(run.getAnswerId()) && run.getErrorCode() != null) {
                diagnostics.putIfAbsent(run.getAnswerId(), safeDiagnostic(run.getErrorCode()));
            }
        }
        return Map.copyOf(diagnostics);
    }

    private String safeDiagnostic(String rawDiagnostic) {
        try {
            return QaAskDiagnostic.valueOf(rawDiagnostic).name();
        } catch (RuntimeException exception) {
            return QaAskDiagnostic.QA_PERSISTENCE_FAILED.name();
        }
    }
    private QaSessionHistoryItemVO toItem(
            QaMessage question, QaAnswer answer, List<QaSessionHistoryCitationVO> citations,
            String diagnosticCode) {
        String status = answer.getAnswerStatus();
        boolean degraded = "FAILED".equals(status);
        List<QaSessionHistoryCitationVO> safeCitations = List.copyOf(citations);
        AgentTrace agentTrace = decodeTrace(answer.getAgentTrace(), status, safeCitations);
        return new QaSessionHistoryItemVO(answer.getPublicId(), question.getSeqNo(),
                question.getContentRedacted(), status,
                new QaAskAnswerVO(answer.getConclusionSummary(), parseStringList(answer.getActionSteps()),
                        parseStringList(answer.getEvidenceChecklist()), parseStringList(answer.getCautions()),
                        answer.getDisclaimerText()),
                safeCitations, degraded, degraded ? diagnosticCode : null,
                question.getCreatedAt(), answer.getCompletedAt(), agentTrace);
    }

    private AgentTrace decodeTrace(
            String rawTrace,
            String status,
            List<QaSessionHistoryCitationVO> citations) {
        if (rawTrace == null || rawTrace.isBlank() || status == null) {
            return null;
        }
        QaAnswerStatus parsedStatus;
        try {
            parsedStatus = QaAnswerStatus.valueOf(status);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        return traceCodec.decodeForAnswer(
                rawTrace,
                parsedStatus,
                citations.stream().map(QaSessionHistoryCitationVO::citationNo).toList());
    }

    private QaSessionHistoryCitationVO toCitation(QaAnswerCitation citation) {
        try {
            return new QaSessionHistoryCitationVO(citation.getCitationNo(),
                    citation.getSourceTitleSnapshot(), citation.getSourceLabelSnapshot(),
                    citation.getSectionSnapshot(), citation.getArticleNoSnapshot(), citation.getQuoteSnapshot(),
                    citation.getSourceUrlSnapshot(), citation.getRelevanceScore());
        } catch (RuntimeException exception) {
            throw persistedStateUnavailable();
        }
    }

    private List<String> parseStringList(String persistedJson) {
        if (persistedJson == null || persistedJson.isBlank()) {
            return List.of();
        }
        try {
            List<String> values = objectMapper.readValue(persistedJson, new TypeReference<List<String>>() { });
            if (values == null || values.stream().anyMatch(value -> value == null)) {
                throw persistedStateUnavailable();
            }
            return List.copyOf(values);
        } catch (ApiOperationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw persistedStateUnavailable();
        }
    }

    private PageVO<QaSessionHistoryItemVO> pageOf(
            List<QaSessionHistoryItemVO> records, Page<QaMessage> page, long pageNo, long pageSize) {
        return new PageVO<>(List.copyOf(records), page.getTotal(), pageNo, pageSize, page.getPages());
    }

    private void validatePage(long pageNo, long pageSize) {
        if (pageNo < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiOperationException(400, "Page parameters are invalid");
        }
    }

    private <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private ApiOperationException persistedStateUnavailable() {
        return new ApiOperationException(500, PERSISTED_STATE_UNAVAILABLE);
    }
}