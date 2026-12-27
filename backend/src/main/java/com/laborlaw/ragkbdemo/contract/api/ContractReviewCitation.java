package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;

/** Trusted legal evidence only. paragraphNo is one-based and null for a whole article. */
public record ContractReviewCitation(int citationNo, String sourceTitle, String sourceLabel, String articleNo,
                                     Integer paragraphNo, String quote, long documentVersionId,
                                     @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate effectiveDate,
                                     double relevanceScore) {
    public ContractReviewCitation {
        if (citationNo < 1 || documentVersionId < 1 || sourceTitle == null || sourceTitle.isBlank()
                || sourceLabel == null || sourceLabel.isBlank() || articleNo == null || articleNo.isBlank()
                || (paragraphNo != null && paragraphNo < 1) || quote == null || quote.isBlank()
                || effectiveDate == null || !Double.isFinite(relevanceScore) || relevanceScore < 0) {
            throw new IllegalArgumentException("invalid legal citation");
        }
    }

    @Override
    public String toString() { return "ContractReviewCitation[citationNo=" + citationNo + "]"; }
}
