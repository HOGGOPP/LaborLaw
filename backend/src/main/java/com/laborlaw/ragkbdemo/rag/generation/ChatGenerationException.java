package com.laborlaw.ragkbdemo.rag.generation;

public class ChatGenerationException extends RuntimeException {

    private final String diagnosticCode;

    public ChatGenerationException(String diagnosticCode, String message) {
        super(message);
        this.diagnosticCode = diagnosticCode;
    }

    public ChatGenerationException(String diagnosticCode, String message, Throwable cause) {
        super(message, cause);
        this.diagnosticCode = diagnosticCode;
    }

    public String getDiagnosticCode() {
        return diagnosticCode;
    }
}
