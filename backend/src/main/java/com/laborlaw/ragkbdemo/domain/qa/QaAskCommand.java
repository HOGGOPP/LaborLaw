package com.laborlaw.ragkbdemo.domain.qa;

import com.laborlaw.ragkbdemo.agent.api.Continuation;

import java.time.LocalDate;

public record QaAskCommand(
        String sessionId,
        String clientRequestId,
        String question,
        String jurisdictionCode,
        LocalDate asOfDate,
        String sessionToken,
        boolean supportsAgentTrace,
        Continuation continuation) {
    public QaAskCommand(String sessionId, String clientRequestId, String question,
                        String jurisdictionCode, LocalDate asOfDate, String sessionToken) {
        this(sessionId, clientRequestId, question, jurisdictionCode, asOfDate, sessionToken, false, null);
    }

    public QaAskCommand {
        sessionId = QaAskContracts.optional(sessionId);
        if (sessionId != null && !sessionId.matches("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}")) {
            throw new IllegalArgumentException("sessionId must be a 26-character public ID");
        }
        clientRequestId = QaAskContracts.required(clientRequestId, "clientRequestId");
        if (clientRequestId.length() > 64) throw new IllegalArgumentException("clientRequestId must not exceed 64 characters");
        question = QaAskContracts.required(question, "question");
        jurisdictionCode = QaAskContracts.required(jurisdictionCode, "jurisdictionCode");
        if (!"CN".equalsIgnoreCase(jurisdictionCode)) throw new IllegalArgumentException("jurisdictionCode must be CN");
        jurisdictionCode = "CN";
        if (asOfDate == null) throw new IllegalArgumentException("asOfDate must not be null");
        if (continuation != null && (!supportsAgentTrace || sessionId == null)) {
            throw new IllegalArgumentException("continuation requires supportsAgentTrace and sessionId");
        }
    }
}

final class QaAskContracts {
    private QaAskContracts() { }
    static String required(String value, String name) {
        String normalized = optional(value);
        if (normalized == null) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
    static String optional(String value) {
        if (value == null) return null;
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }
    static long positive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }
}
