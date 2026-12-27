package com.laborlaw.ragkbdemo.contract.api;

import java.util.Objects;

/** A real span in one redacted paragraph. Offsets are absolute, zero-based and end-exclusive. */
public record ContractClause(String clauseId, String title, Category category, int paragraphIndex,
                             int startOffset, int endOffset, String redactedExcerpt,
                             double extractionConfidence, MandatoryKey mandatoryKey) {
    public enum Category {
        PARTIES, TERM, PROBATION, WORK_CONTENT, WORK_LOCATION, WORKING_HOURS, LEAVE, REMUNERATION,
        SOCIAL_INSURANCE, LABOR_PROTECTION, TRAINING, CONFIDENTIALITY, NON_COMPETE, PENALTY,
        TERMINATION, DISPUTE_RESOLUTION, OTHER
    }

    public enum MandatoryKey {
        EMPLOYER, EMPLOYEE, TERM, WORK_CONTENT_AND_LOCATION, HOURS_AND_LEAVE, REMUNERATION,
        SOCIAL_INSURANCE, LABOR_PROTECTION, OTHER_REQUIRED
    }

    public ContractClause {
        Objects.requireNonNull(category, "category");
        if (clauseId == null || clauseId.isBlank() || title == null || title.isBlank()
                || redactedExcerpt == null || redactedExcerpt.isBlank()
                || paragraphIndex < 0 || startOffset < 0 || endOffset <= startOffset
                || !Double.isFinite(extractionConfidence) || extractionConfidence < 0 || extractionConfidence > 1) {
            throw new IllegalArgumentException("invalid clause");
        }
    }

    @Override
    public String toString() { return "ContractClause[category=" + category + "]"; }
}
