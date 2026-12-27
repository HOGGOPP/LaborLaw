package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

/** The only pipeline input that can contain raw text. Never log or persist this request. */
public record ContractReviewRequest(String clientRequestId, String text, Scope scope, String jurisdictionCode) {
    public enum Scope { FULL, EXCERPT }

    private static final Set<String> FIELDS = Set.of("clientRequestId", "text", "scope", "jurisdictionCode");

    public ContractReviewRequest {
        scope = scope == null ? Scope.EXCERPT : scope;
        jurisdictionCode = jurisdictionCode == null ? "CN" : jurisdictionCode;
        if (clientRequestId == null || clientRequestId.isBlank() || clientRequestId.length() > 64
                || text == null || text.isBlank() || !"CN".equals(jurisdictionCode)) {
            throw ContractReviewErrorCode.INVALID_REQUEST.failure();
        }
    }

    // Reject coercion (especially numeric enum ordinals that could silently select FULL).
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static ContractReviewRequest fromJson(JsonNode body) {
        if (!body.isObject()) throw ContractReviewErrorCode.INVALID_REQUEST.failure();
        body.fieldNames().forEachRemaining(name -> {
            if (!FIELDS.contains(name) || !body.get(name).isTextual()) {
                throw ContractReviewErrorCode.INVALID_REQUEST.failure();
            }
        });
        Scope scope = switch (body.path("scope").asText("EXCERPT")) {
            case "EXCERPT" -> Scope.EXCERPT;
            case "FULL" -> Scope.FULL;
            default -> throw ContractReviewErrorCode.INVALID_REQUEST.failure();
        };
        return new ContractReviewRequest(body.path("clientRequestId").textValue(), body.path("text").textValue(),
                scope, body.path("jurisdictionCode").textValue());
    }

    /** Call at ingress after the independent byte limit. Count Unicode code points, not UTF-16 units. */
    public void checkTextLimit(int maxTextCodePoints) {
        if (text.codePointCount(0, text.length()) > maxTextCodePoints) {
            throw ContractReviewErrorCode.TEXT_TOO_LONG.failure();
        }
    }

    @Override
    public String toString() { return "ContractReviewRequest[scope=" + scope + "]"; }
}
