package com.laborlaw.ragkbdemo.contract.api;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

/** Agent 1. Preserve redacted offsets and only infer missing candidates for FULL input. */
@FunctionalInterface
public interface ClauseExtractor {
    ClauseExtractionResult extract(RedactedContractInput input, RequestBudget budget);
}
