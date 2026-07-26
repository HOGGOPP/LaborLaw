package com.laborlaw.ragkbdemo.exception;

import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;

public final class QaAskException extends RuntimeException {
    public static final String MESSAGE = "The answer could not be completed safely.";
    private final int statusCode;
    private final String diagnosticCode;
    private final QaAskResult result;
    public QaAskException(int statusCode, String diagnosticCode, String message, QaAskResult result) {
        super(requireMessage(message));
        if (statusCode < 500 || statusCode > 599) throw new IllegalArgumentException("invalid QA status");
        QaAskDiagnostic diagnostic = QaAskDiagnostic.valueOf(diagnosticCode);
        if (result == null || result.status() != QaAnswerStatus.FAILED || !result.degraded()
                || !diagnostic.name().equals(result.diagnosticCode())) throw new IllegalArgumentException("invalid QA result");
        this.statusCode=statusCode; this.diagnosticCode=diagnostic.name(); this.result=result;
    }
    private static String requireMessage(String message) { if (!MESSAGE.equals(message)) throw new IllegalArgumentException("invalid QA message"); return message; }
    public int getStatusCode(){return statusCode;} public String getDiagnosticCode(){return diagnosticCode;} public QaAskResult getResult(){return result;}
}
