package com.laborlaw.ragkbdemo.ingestion.index;

public final class KnowledgeIndexException extends RuntimeException {
    private final String diagnosticCode;

    public KnowledgeIndexException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
