package com.laborlaw.ragkbdemo.rag.generation;

public record ChatGenerationResponse(
        String rawText,
        String modelName,
        String finishReason,
        int inputTokens,
        int outputTokens
) {
}
