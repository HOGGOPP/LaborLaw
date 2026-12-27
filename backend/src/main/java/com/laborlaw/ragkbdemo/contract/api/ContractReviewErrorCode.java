package com.laborlaw.ragkbdemo.contract.api;

import org.springframework.http.HttpStatus;

/** Public codes and fixed messages only. Never pass through parser, provider or validation details. */
public enum ContractReviewErrorCode {
    DISABLED(HttpStatus.NOT_FOUND, "Not found"),
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "合同审查请求无效"),
    BODY_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "请求体超过大小限制"),
    TEXT_TOO_LONG(HttpStatus.PAYLOAD_TOO_LARGE, "合同文本超过长度限制"),
    PRIVACY_BLOCKED(HttpStatus.UNPROCESSABLE_ENTITY, "无法确认脱敏安全，请移除敏感信息后重试"),
    INDEX_MISMATCH(HttpStatus.SERVICE_UNAVAILABLE, "合同审查索引不可用"),
    SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "合同审查服务暂不可用"),
    BUDGET_EXCEEDED(HttpStatus.GATEWAY_TIMEOUT, "合同审查超时"),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "合同审查失败");

    private final HttpStatus httpStatus;
    private final String message;

    ContractReviewErrorCode(HttpStatus httpStatus, String message) {
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public HttpStatus httpStatus() { return httpStatus; }
    public String message() { return message; }
    public Failure failure() { return new Failure(this); }

    public record ErrorData(ContractReviewErrorCode errorCode) { }

    /** Typed signal for all stages. Only ErrorData is serialized by the HTTP adapter. */
    public static final class Failure extends RuntimeException {
        private final ContractReviewErrorCode code;

        private Failure(ContractReviewErrorCode code) {
            super(code.message());
            this.code = code;
        }

        public ContractReviewErrorCode code() { return code; }
    }
}
