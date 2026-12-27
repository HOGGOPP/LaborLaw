package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Objects;

/** Closed public projection. No text, IDs, facts, prompt fragments or provider diagnostics. */
public record ReviewTrace(int version, boolean partial, List<Stage> stages,
                          @JsonProperty("public_citation_nos") List<Integer> publicCitationNos) {
    public static final int VERSION = 1;

    public enum StageName { EXTRACT, REVIEW, AUDIT }
    public enum StageStatus { COMPLETED, PARTIAL, SKIPPED, FAILED }
    public enum ReasonCode {
        NO_CLAUSES, LOW_CONFIDENCE, INSUFFICIENT_EVIDENCE, AMBIGUOUS_PROVISION, REPEALED_PROVISION,
        INVALID_VERSION, UNSUPPORTED_CLAIM, QUERY_LIMIT, TIMEOUT, RETRIEVAL_FAILED,
        GENERATION_FAILED, INVALID_OUTPUT, AUDIT_FAILED
    }

    public record Stage(StageName name, StageStatus status, @JsonProperty("elapsed_ms") long elapsedMs,
                        @JsonProperty("input_count") int inputCount, @JsonProperty("output_count") int outputCount,
                        @JsonProperty("reason_code") ReasonCode reasonCode) {
        public Stage {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(status, "status");
            if (elapsedMs < 0 || inputCount < 0 || outputCount < 0) {
                throw new IllegalArgumentException("negative stage metric");
            }
            if ((status == StageStatus.COMPLETED) != (reasonCode == null)) {
                throw new IllegalArgumentException("non-completed stages require a reason code");
            }
        }
    }

    public ReviewTrace(boolean partial, List<Stage> stages, List<Integer> publicCitationNos) {
        this(VERSION, partial, stages, publicCitationNos);
    }

    public ReviewTrace {
        if (version != VERSION) throw new IllegalArgumentException("unsupported review trace version");
        stages = List.copyOf(stages);
        if (!stages.stream().map(Stage::name).toList().equals(List.of(StageName.values()))) {
            throw new IllegalArgumentException("expected EXTRACT, REVIEW and AUDIT in order");
        }
        publicCitationNos = List.copyOf(publicCitationNos);
        for (int i = 0; i < publicCitationNos.size(); i++) {
            if (publicCitationNos.get(i) != i + 1) {
                throw new IllegalArgumentException("public citation numbers must be consecutive from 1");
            }
        }
    }
}
