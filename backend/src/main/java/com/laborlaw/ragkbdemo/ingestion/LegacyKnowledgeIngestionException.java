package com.laborlaw.ragkbdemo.ingestion;

public final class LegacyKnowledgeIngestionException
        extends RuntimeException {
    private final int statusCode;
    private final String diagnosticCode;
    private final LegacyIngestionJobView job;

    public LegacyKnowledgeIngestionException(
            int statusCode,
            String diagnosticCode,
            String safeMessage,
            LegacyIngestionJobView job
    ) {
        super(safeMessage);
        this.statusCode = statusCode;
        this.diagnosticCode = diagnosticCode;
        this.job = job;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }

    public LegacyIngestionJobView getJob() {
        return job;
    }
}
