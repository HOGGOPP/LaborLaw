package com.laborlaw.ragkbdemo.domain.qa;

import java.math.BigDecimal;

public record QaAskCitation(
        int citationNo, long chunkRefId, long documentVersionId, String sourceTitle,
        String sourceLabel, String section, String articleNo, String quote,
        String sourceUrl, BigDecimal relevanceScore) {
    public QaAskCitation {
        if (citationNo <= 0) throw new IllegalArgumentException("citationNo must be positive");
        QaAskContracts.positive(chunkRefId, "chunkRefId");
        QaAskContracts.positive(documentVersionId, "documentVersionId");
        sourceTitle = QaAskContracts.optional(sourceTitle);
        sourceLabel = QaAskContracts.optional(sourceLabel);
        section = QaAskContracts.optional(section);
        articleNo = QaAskContracts.optional(articleNo);
        quote = QaAskContracts.optional(quote);
        sourceUrl = QaAskContracts.optional(sourceUrl);
        if (relevanceScore == null) throw new IllegalArgumentException("relevanceScore must not be null");
    }
}
