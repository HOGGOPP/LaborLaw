package com.laborlaw.ragkbdemo.rag.retrieval;

import java.time.LocalDate;

public record RagRetrievalRequest(
        String question,
        int topK,
        double minScore,
        String jurisdictionCode,
        LocalDate asOfDate
) {
    public RagRetrievalRequest {
        question = normalize(question);
        jurisdictionCode = normalize(jurisdictionCode);
        if (question.isEmpty()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (topK < 1 || topK > 10) {
            throw new IllegalArgumentException("topK must be between 1 and 10");
        }
        if (!Double.isFinite(minScore) || minScore < 0 || minScore > 1) {
            throw new IllegalArgumentException("minScore must be between 0 and 1");
        }
        if (jurisdictionCode.isEmpty()) {
            throw new IllegalArgumentException("jurisdictionCode must not be blank");
        }
        if (asOfDate == null) {
            throw new IllegalArgumentException("asOfDate must not be null");
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
