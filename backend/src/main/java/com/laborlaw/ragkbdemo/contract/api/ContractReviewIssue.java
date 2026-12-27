package com.laborlaw.ragkbdemo.contract.api;

import java.util.List;
import java.util.Objects;

public record ContractReviewIssue(String issueId, String clauseId, String ruleId, Level level,
                                  VerificationStatus verificationStatus, String reason,
                                  List<Integer> citationNos, String suggestion,
                                  ReviewTrace.ReasonCode unverifiedReasonCode) {
    /** In descending order of precedence for verified findings. */
    public enum Level { HIGH, MEDIUM, LOW, MISSING, PASS }
    public enum VerificationStatus { VERIFIED, UNVERIFIED }

    public ContractReviewIssue {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(verificationStatus, "verificationStatus");
        citationNos = List.copyOf(citationNos);
        if (issueId == null || issueId.isBlank() || ruleId == null || ruleId.isBlank()
                || reason == null || reason.isBlank() || suggestion == null || suggestion.isBlank()
                || (level == Level.MISSING) != (clauseId == null) || (clauseId != null && clauseId.isBlank())) {
            throw new IllegalArgumentException("invalid review issue");
        }
        if (verificationStatus == VerificationStatus.VERIFIED) {
            if (unverifiedReasonCode != null || citationNos.isEmpty() || citationNos.stream().anyMatch(n -> n < 1)
                    || citationNos.stream().distinct().count() != citationNos.size()) {
                throw new IllegalArgumentException("verified issues require distinct positive citations");
            }
        } else if (level == Level.PASS || !citationNos.isEmpty() || unverifiedReasonCode == null) {
            throw new IllegalArgumentException("unverified issues require a reason code and no citations or pass");
        }
    }

    @Override
    public String toString() { return "ContractReviewIssue[verificationStatus=" + verificationStatus + "]"; }
}
