package com.laborlaw.ragkbdemo.ingestion;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;

public record LegacyIngestionJobView(
        @JsonProperty("job_key") String jobKey,
        @JsonProperty("legacy_document_id") Long legacyDocumentId,
        @JsonProperty("document_id") Long documentId,
        @JsonProperty("document_version_id") Long documentVersionId,
        String status,
        @JsonProperty("attempt_no") Integer attemptNo,
        @JsonProperty("chunks_total") Integer chunksTotal,
        @JsonProperty("chunks_indexed") Integer chunksIndexed,
        @JsonProperty("error_code") String errorCode,
        @JsonProperty("created_at") LocalDateTime createdAt,
        @JsonProperty("started_at") LocalDateTime startedAt,
        @JsonProperty("finished_at") LocalDateTime finishedAt
) {
}
