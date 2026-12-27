package com.laborlaw.ragkbdemo.contract.api;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.time.LocalDate;

/**
 * Agent 3. Recheck direct support and BEFORE_PUBLICATION validity. Remove disallowed evidence,
 * downgrade unsupported issues, renumber citations globally and recompute the summary and trace.
 */
@FunctionalInterface
public interface ContractComplianceAuditor {
    ContractReviewReport audit(String reviewId, LocalDate asOfDate, ClauseExtractionResult extraction,
                               ContractRiskReviewer.Result review, LegalValidityChecker checker, RequestBudget budget);
}
