package com.laborlaw.ragkbdemo.exception;

import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;

public final class QaAskException extends RuntimeException {
    private final int statusCode;
    private final String diagnosticCode;
    private final QaAskResult result;
    public QaAskException(int statusCode, String diagnosticCode, String message, QaAskResult result) {
        super(requireFixedMessage(message));
        if (statusCode < 400 || statusCode > 599) throw new IllegalArgumentException("invalid QA status");
        if (diagnosticCode == null || diagnosticCode.isBlank()) throw new IllegalArgumentException("diagnostic is required");
        if (result == null) throw new IllegalArgumentException("result is required");
        this.statusCode = statusCode; this.diagnosticCode = diagnosticCode; this.result = result;
    }
    private static String requireFixedMessage(String message) {
        if (!"The answer could not be completed safely.".equals(message)) throw new IllegalArgumentException("invalid QA message");
        return message;
    }
    public int getStatusCode() { return statusCode; }
    public String getDiagnosticCode() { return diagnosticCode; }
    public QaAskResult getResult() { return result; }
}
