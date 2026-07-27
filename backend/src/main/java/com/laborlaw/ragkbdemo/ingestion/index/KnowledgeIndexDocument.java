package com.laborlaw.ragkbdemo.ingestion.index;

import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;

import java.time.LocalDate;
import java.util.List;

public record KnowledgeIndexDocument(
        String esDocumentId,
        long chunkRefId,
        long documentVersionId,
        long ingestionJobId,
        String documentStatus,
        String jurisdictionCode,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String sourceUrl,
        String content,
        List<Double> contentVector,
        int authorityLevel,
        LocalDate effectiveFrom,
        LocalDate effectiveTo
) {
    public KnowledgeIndexDocument {
        if (esDocumentId == null || esDocumentId.isBlank()) {
            throw new IllegalArgumentException("esDocumentId must not be blank");
        }
        if (chunkRefId <= 0 || documentVersionId <= 0 || ingestionJobId <= 0) {
            throw new IllegalArgumentException("formal IDs must be positive");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        if (contentVector == null || contentVector.isEmpty()) {
            throw new IllegalArgumentException("contentVector must not be empty");
        }
        if (!EmbeddingVectorValidator.hasOnlyFiniteValues(contentVector)) {
            throw new IllegalArgumentException(
                    "contentVector values must be finite numbers");
        }
        contentVector = List.copyOf(contentVector);
    }
}
