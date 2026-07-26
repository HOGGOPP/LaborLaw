package com.laborlaw.ragkbdemo.domain.qa;

import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;

import java.util.List;
import java.util.Objects;

/** Provider metadata is intentionally absent; citations are resolved trusted hits only. */
public record StructuredLegalAnswer(
        String conclusionSummary, List<Claim> claims, List<String> actionSteps,
        List<String> evidenceChecklist, List<String> cautions, String disclaimer
) {
    public static final String FIXED_DISCLAIMER = "本回答仅供参考，不构成正式法律意见。";

    public StructuredLegalAnswer {
        conclusionSummary = required(conclusionSummary, "conclusionSummary");
        claims = List.copyOf(claims == null ? List.of() : claims);
        actionSteps = List.copyOf(actionSteps == null ? List.of() : actionSteps);
        evidenceChecklist = List.copyOf(evidenceChecklist == null ? List.of() : evidenceChecklist);
        cautions = List.copyOf(cautions == null ? List.of() : cautions);
        disclaimer = FIXED_DISCLAIMER;
    }

    public record Claim(int claimNo, ClaimType claimType, String claimText, List<RagRetrievalHit> citations) {
        public Claim {
            if (claimNo <= 0) throw new IllegalArgumentException("claimNo must be positive");
            if (claimType == null) throw new IllegalArgumentException("claimType must not be null");
            claimText = required(claimText, "claimText");
            citations = List.copyOf(citations == null ? List.of() : citations);
            if (citations.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("citations must not contain null");
            }
        }
    }

    public enum ClaimType { CONCLUSION, LEGAL_BASIS, PROCEDURE, RISK }

    private static String required(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }
}
