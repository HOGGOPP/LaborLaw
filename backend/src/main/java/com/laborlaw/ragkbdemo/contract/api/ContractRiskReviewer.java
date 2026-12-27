package com.laborlaw.ragkbdemo.contract.api;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.time.LocalDate;
import java.util.List;

/** Agent 2. Use facts only in local rules. Require BEFORE_MODEL validity before using legal evidence. */
@FunctionalInterface
public interface ContractRiskReviewer {
    Result review(ClauseExtractionResult extraction, RedactedContractInput.LocalFacts localFacts,
                  LocalDate asOfDate, LegalValidityChecker checker, RequestBudget budget);

    /** Internal draft. Citation numbers must be unique within this result, but may have gaps. */
    record Result(List<ContractReviewIssue> issues, List<ContractReviewCitation> citations,
                  List<ReviewTrace.ReasonCode> warnings, long elapsedMs) {
        public Result {
            issues = List.copyOf(issues);
            citations = List.copyOf(citations);
            warnings = List.copyOf(warnings);
            if (elapsedMs < 0) throw new IllegalArgumentException("negative review time");
        }
    }
}
