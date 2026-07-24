package com.laborlaw.ragkbdemo.rag.retrieval;

import java.time.LocalDate;

public record RetrievalCandidate(
        Long chunkRefId,
        Long documentVersionId,
        double score,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String sourceUrl,
        String quote,
        Integer authorityLevel,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String documentStatus,
        String jurisdictionCode
) {
}
