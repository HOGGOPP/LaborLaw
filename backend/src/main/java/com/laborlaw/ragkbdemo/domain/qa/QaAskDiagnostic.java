package com.laborlaw.ragkbdemo.domain.qa;

public enum QaAskDiagnostic {
    RETRIEVAL_EMBEDDING_UNAVAILABLE,
    RETRIEVAL_SEARCH_UNAVAILABLE,
    CHAT_CONFIGURATION_ERROR,
    CHAT_TIMEOUT,
    CHAT_RATE_LIMITED,
    CHAT_UNAVAILABLE,
    CHAT_PROTOCOL_ERROR,
    ANSWER_STRUCTURE_INVALID,
    QA_PERSISTENCE_FAILED,
    QA_GENERATION_STALE;

    public String publicMessage() {
        return switch (this) {
            case CHAT_UNAVAILABLE -> "大模型服务暂不可用，请稍后重试。";
            case CHAT_TIMEOUT -> "大模型响应超时，请稍后重试。";
            case CHAT_RATE_LIMITED -> "大模型请求已限流，请稍后再试。";
            case RETRIEVAL_EMBEDDING_UNAVAILABLE, RETRIEVAL_SEARCH_UNAVAILABLE ->
                    "知识库检索服务暂不可用，请稍后重试。";
            default -> "回答生成失败，请稍后重试。";
        };
    }
}
