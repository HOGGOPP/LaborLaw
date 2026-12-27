package com.laborlaw.ragkbdemo.contract.api;

/** Stateless entry point. Failures use ContractReviewErrorCode.Failure, never an unaudited draft. */
@FunctionalInterface
public interface ContractReviewPipeline {
    ContractReviewReport review(ContractReviewRequest request);
}
