package com.laborlaw.ragkbdemo.rag.retrieval;

public class RagRetrievalException extends RuntimeException {
    private final String diagnosticCode;

    public RagRetrievalException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public RagRetrievalException(String diagnosticCode, String message, Throwable cause) {
        super(message, cause);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
