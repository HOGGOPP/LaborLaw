package com.laborlaw.ragkbdemo.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;

import java.time.LocalDateTime;
import java.util.List;

public record QaSessionHistoryItemVO(
        String answerId,
        int sequenceNo,
        String question,
        String status,
        QaAskAnswerVO answer,
        List<QaSessionHistoryCitationVO> citations,
        boolean degraded,
        String diagnosticCode,
        LocalDateTime createdAt,
        LocalDateTime completedAt,
        @JsonProperty("agent_trace") @JsonInclude(JsonInclude.Include.NON_NULL) AgentTrace agentTrace
) {
    public QaSessionHistoryItemVO {
        if (agentTrace != null) {
            citations = citations == null ? List.of() : List.copyOf(citations);
            agentTrace.validateCitations(citations.stream().map(QaSessionHistoryCitationVO::citationNo).toList());
        }
    }

    public QaSessionHistoryItemVO(String answerId, int sequenceNo, String question, String status,
                                  QaAskAnswerVO answer, List<QaSessionHistoryCitationVO> citations,
                                  boolean degraded, String diagnosticCode,
                                  LocalDateTime createdAt, LocalDateTime completedAt) {
        this(answerId, sequenceNo, question, status, answer, citations, degraded, diagnosticCode,
                createdAt, completedAt, null);
    }
}
