package com.laborlaw.ragkbdemo.contract.api;

import java.util.List;
import java.util.Objects;

public record ClauseExtractionResult(List<ContractClause> clauses,
                                     List<ContractClause.MandatoryKey> missingCandidates,
                                     List<ReviewTrace.ReasonCode> warnings, ContractReviewRequest.Scope scope,
                                     long elapsedMs) {
    public ClauseExtractionResult {
        clauses = List.copyOf(clauses);
        missingCandidates = List.copyOf(missingCandidates);
        warnings = List.copyOf(warnings);
        Objects.requireNonNull(scope, "scope");
        if (scope != ContractReviewRequest.Scope.FULL && !missingCandidates.isEmpty()) {
            throw new IllegalArgumentException("only FULL reviews may infer missing clauses");
        }
        if (elapsedMs < 0) throw new IllegalArgumentException("negative extraction time");
    }
}
