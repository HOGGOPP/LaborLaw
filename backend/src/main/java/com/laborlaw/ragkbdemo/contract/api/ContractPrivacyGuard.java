package com.laborlaw.ragkbdemo.contract.api;

/** Local only. Throw PRIVACY_BLOCKED.failure() if safe redaction cannot be established. */
@FunctionalInterface
public interface ContractPrivacyGuard {
    RedactedContractInput redact(ContractReviewRequest request);
}
