package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/** Internal only. Redaction can change length. All ranges refer to the same redacted UTF-16 string. */
public record RedactedContractInput(String redactedText, ContractReviewRequest.Scope scope,
                                    List<Paragraph> paragraphs, @JsonIgnore LocalFacts localFacts,
                                    @JsonIgnore PrivacyAudit privacyAudit) {
    public RedactedContractInput {
        if (privacyAudit == null || !privacyAudit.safeForExternalUse()) {
            throw ContractReviewErrorCode.PRIVACY_BLOCKED.failure();
        }
        Objects.requireNonNull(redactedText, "redactedText");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(localFacts, "localFacts");
        paragraphs = List.copyOf(paragraphs);
        int previousEnd = 0;
        for (int i = 0; i < paragraphs.size(); i++) {
            Paragraph p = paragraphs.get(i);
            if (p.paragraphIndex() != i || p.startOffset() < previousEnd || p.endOffset() > redactedText.length()) {
                throw new IllegalArgumentException("invalid paragraph order or bounds");
            }
            previousEnd = p.endOffset();
        }
    }

    public record Paragraph(int paragraphIndex, int startOffset, int endOffset) {
        public Paragraph {
            if (paragraphIndex < 0 || startOffset < 0 || endOffset <= startOffset) {
                throw new IllegalArgumentException("invalid paragraph range");
            }
        }
    }

    /** Closed allowlist for local rule evaluation. Null means unknown. Never send facts to a model. */
    public record LocalFacts(Integer termMonths, Boolean openEnded, Integer probationMonths,
                             Integer nonCompeteMonths, @JsonIgnore BigDecimal monthlySalary,
                             @JsonIgnore BigDecimal probationSalary) {
        @Override
        public String toString() { return "LocalFacts[private]"; }
    }

    public record PrivacyAudit(int redactionCount, boolean safeForExternalUse) {
        public PrivacyAudit {
            if (redactionCount < 0) throw new IllegalArgumentException("negative redaction count");
        }
    }

    @Override
    public String toString() { return "RedactedContractInput[paragraphCount=" + paragraphs.size() + "]"; }
}
