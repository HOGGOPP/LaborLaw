package com.laborlaw.ragkbdemo.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;

import java.util.List;

public record QaAskResultVO(
        String sessionId, String sessionToken, String answerId, String status, QaAskAnswerVO answer,
        List<QaAskCitationVO> citations, boolean degraded, String diagnosticCode,
        @JsonProperty("agent_trace") @JsonInclude(JsonInclude.Include.NON_NULL) AgentTrace agentTrace) {
    public QaAskResultVO(String sessionId, String sessionToken, String answerId, String status,
                         QaAskAnswerVO answer, List<QaAskCitationVO> citations, boolean degraded,
                         String diagnosticCode) {
        this(sessionId, sessionToken, answerId, status, answer, citations, degraded, diagnosticCode, null);
    }
}
