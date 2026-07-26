package com.laborlaw.ragkbdemo.exception;

import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;

public final class QaAskException extends RuntimeException {
    private final int statusCode;
    private final String diagnosticCode;
    private final QaAskResult result;
    public QaAskException(int statusCode, String diagnosticCode, String message, QaAskResult result) {
        super(message); this.statusCode = statusCode; this.diagnosticCode = diagnosticCode; this.result = result;
    }
    public int getStatusCode() { return statusCode; }
    public String getDiagnosticCode() { return diagnosticCode; }
    public QaAskResult getResult() { return result; }
}
