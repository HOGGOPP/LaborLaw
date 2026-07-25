package com.laborlaw.ragkbdemo.domain.qa;

public record QaAskPreparation(
        long sessionInternalId, String sessionId, String issuedSessionToken,
        long questionMessageId, long assistantMessageId, long answerInternalId,
        String answerId, long generationRunId, long promptVersionId,
        String promptTemplate, String redactedQuestion, Disposition disposition,
        QaAskResult persistedResult) {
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
    }
    public enum Disposition { NEW, GENERATING, TERMINAL }
    public boolean hasPersistedResult() { return disposition != Disposition.NEW; }
}
