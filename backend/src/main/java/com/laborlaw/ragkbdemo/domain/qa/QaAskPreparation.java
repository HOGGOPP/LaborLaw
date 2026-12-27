package com.laborlaw.ragkbdemo.domain.qa;

import com.laborlaw.ragkbdemo.agent.api.Continuation;

public record QaAskPreparation(
        long sessionInternalId, String sessionId, String issuedSessionToken,
        long questionMessageId, long assistantMessageId, long answerInternalId,
        String answerId, long generationRunId, long promptVersionId,
        String promptTemplate, String redactedQuestion, Disposition disposition,
        QaAskResult persistedResult, boolean supportsAgentTrace, Continuation continuation) {
    public QaAskPreparation(long sessionInternalId, String sessionId, String issuedSessionToken,
                            long questionMessageId, long assistantMessageId, long answerInternalId,
                            String answerId, long generationRunId, long promptVersionId,
                            String promptTemplate, String redactedQuestion, Disposition disposition,
                            QaAskResult persistedResult) {
        this(sessionInternalId, sessionId, issuedSessionToken, questionMessageId, assistantMessageId,
                answerInternalId, answerId, generationRunId, promptVersionId, promptTemplate,
                redactedQuestion, disposition, persistedResult, false, null);
    }

    public QaAskPreparation {
        QaAskContracts.positive(sessionInternalId, "sessionInternalId");
        sessionId = QaAskContracts.required(sessionId, "sessionId");
        issuedSessionToken = QaAskContracts.optional(issuedSessionToken);
        QaAskContracts.positive(questionMessageId, "questionMessageId");
        QaAskContracts.positive(assistantMessageId, "assistantMessageId");
        QaAskContracts.positive(answerInternalId, "answerInternalId");
        answerId = QaAskContracts.required(answerId, "answerId");
        QaAskContracts.positive(generationRunId, "generationRunId");
        QaAskContracts.positive(promptVersionId, "promptVersionId");
        promptTemplate = QaAskContracts.required(promptTemplate, "promptTemplate");
        redactedQuestion = QaAskContracts.required(redactedQuestion, "redactedQuestion");
        if (disposition == null) throw new IllegalArgumentException("disposition must not be null");
        if (disposition == Disposition.TERMINAL && persistedResult == null) throw new IllegalArgumentException("persistedResult is required for terminal preparation");
        if (continuation != null && !supportsAgentTrace) {
            throw new IllegalArgumentException("continuation requires supportsAgentTrace");
        }
    }
    public enum Disposition { NEW, GENERATING, TERMINAL }
    public boolean hasPersistedResult() { return disposition != Disposition.NEW; }
}
