package com.laborlaw.ragkbdemo.domain.qa;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;

import java.util.List;
import java.util.Locale;

public record QaAskResult(
        String sessionId, String sessionToken, String answerId, QaAnswerStatus status,
        String conclusionSummary, List<String> actionSteps, List<String> evidenceChecklist,
        List<String> cautions, String disclaimer, List<QaAskCitation> citations,
        boolean degraded, String diagnosticCode,
        @JsonProperty("agent_trace") @JsonInclude(JsonInclude.Include.NON_NULL) AgentTrace agentTrace) {
    public QaAskResult(String sessionId, String sessionToken, String answerId, QaAnswerStatus status,
                       String conclusionSummary, List<String> actionSteps, List<String> evidenceChecklist,
                       List<String> cautions, String disclaimer, List<QaAskCitation> citations,
                       boolean degraded, String diagnosticCode) {
        this(sessionId, sessionToken, answerId, status, conclusionSummary, actionSteps, evidenceChecklist,
                cautions, disclaimer, citations, degraded, diagnosticCode, null);
    }

    public QaAskResult {
        sessionId = QaAskContracts.required(sessionId, "sessionId");
        sessionToken = QaAskContracts.optional(sessionToken);
        answerId = QaAskContracts.required(answerId, "answerId");
        if (status == null) throw new IllegalArgumentException("status must not be null");
        conclusionSummary = QaAskContracts.optional(conclusionSummary);
        actionSteps = strings(actionSteps);
        evidenceChecklist = strings(evidenceChecklist);
        cautions = strings(cautions);
        disclaimer = QaAskContracts.optional(disclaimer);
        citations = List.copyOf(citations == null ? List.of() : citations);
        diagnosticCode = degraded ? safeDiagnostic(diagnosticCode) : null;
        if (agentTrace != null) {
            if (agentTrace.partial() && status != QaAnswerStatus.COMPLETED) {
                throw new IllegalArgumentException("partial answers require COMPLETED");
            }
            agentTrace.validateCitations(citations.stream().map(QaAskCitation::citationNo).toList());
        }
    }

    private static String safeDiagnostic(String diagnosticCode) {
        String normalized = QaAskContracts.required(diagnosticCode, "diagnosticCode");
        try {
            return QaAskDiagnostic.valueOf(normalized.toUpperCase(Locale.ROOT)).name();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("diagnosticCode must be a known QA diagnostic");
        }
    }

    private static List<String> strings(List<String> values) {
        if (values == null || values.isEmpty()) return List.of();
        return values.stream().map(QaAskContracts::optional).filter(value -> value != null).toList();
    }
}
