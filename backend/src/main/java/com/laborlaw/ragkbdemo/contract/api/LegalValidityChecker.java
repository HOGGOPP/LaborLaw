package com.laborlaw.ragkbdemo.contract.api;

import java.time.LocalDate;

/**
 * Recheck the exact trusted version, article, paragraph AND quote at both checkpoints.
 * Only VALID permits use. A whole or mixed article containing a repealed paragraph is ambiguous.
 * For Interpretation I, Art. 32, from 2025-09-01 reject para. 1 without excluding para. 2.
 */
@FunctionalInterface
public interface LegalValidityChecker {
    enum Checkpoint { BEFORE_MODEL, BEFORE_PUBLICATION }
    enum Verdict { VALID, REPEALED, NOT_YET_EFFECTIVE, EXPIRED, AMBIGUOUS, UNKNOWN }

    Verdict check(ContractReviewCitation citation, LocalDate asOfDate, Checkpoint checkpoint);
}
