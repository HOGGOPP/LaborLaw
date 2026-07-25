package com.laborlaw.ragkbdemo.rag.generation;

import java.util.List;

public record ChatGenerationRequest(
        String systemPrompt,
        String question,
        List<String> contextBlocks,
        String responseSchema,
        String requestId
) {
    public ChatGenerationRequest {
        systemPrompt = normalize(systemPrompt);
        question = normalize(question);
        responseSchema = normalize(responseSchema);
        requestId = normalize(requestId);
        contextBlocks = List.copyOf(contextBlocks == null ? List.of() : contextBlocks);
        if (systemPrompt.isEmpty()) {
            throw new IllegalArgumentException("systemPrompt must not be blank");
        }
        if (question.isEmpty()) {
            throw new IllegalArgumentException("question must not be blank");
        }
        if (responseSchema.isEmpty()) {
            throw new IllegalArgumentException("responseSchema must not be blank");
        }
        if (requestId.isEmpty()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
