package com.laborlaw.ragkbdemo.ingestion;

public record PreparedChunkRef(
        long chunkRefId,
        long documentVersionId,
        long ingestionJobId,
        String esDocumentId,
        LegacyChunkDraft draft
) {
}
