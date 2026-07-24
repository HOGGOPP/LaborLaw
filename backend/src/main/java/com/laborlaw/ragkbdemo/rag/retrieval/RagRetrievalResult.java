package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public record RagRetrievalResult(
        List<RagRetrievalHit> hits,
        boolean degraded,
        String diagnosticCode
) {
    public RagRetrievalResult {
        hits = List.copyOf(hits == null ? List.of() : hits);
        if (degraded && (diagnosticCode == null || diagnosticCode.isBlank())) {
            throw new IllegalArgumentException(
                    "diagnosticCode is required for degraded results");
        }
        if (!degraded) {
            diagnosticCode = null;
        }
    }

    public static RagRetrievalResult success(List<RagRetrievalHit> hits) {
        return new RagRetrievalResult(hits, false, null);
    }

    public static RagRetrievalResult degraded(String diagnosticCode) {
        return new RagRetrievalResult(List.of(), true, diagnosticCode);
    }
}
