package com.laborlaw.ragkbdemo.contract.risk;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput.LocalFacts;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrieval;
import com.laborlaw.ragkbdemo.contract.risk.ReviewCalls.Outcome;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;

public final class DefaultContractRiskReviewer implements ContractRiskReviewer {
    private final ContractRetrieval retrieval;
    private final ChatGenerationGateway generation;
    private final ContractReviewProperties properties;

    public DefaultContractRiskReviewer(ContractRetrieval retrieval, ChatGenerationGateway generation,
                                       ContractReviewProperties properties) {
        this.retrieval = Objects.requireNonNull(retrieval);
        this.generation = Objects.requireNonNull(generation);
        this.properties = Objects.requireNonNull(properties);
    }

    @Override
    public Result review(ClauseExtractionResult extraction, LocalFacts localFacts, LocalDate asOfDate,
                         LegalValidityChecker checker, RequestBudget budget) {
        long start = System.nanoTime();
        var items = ReviewItem.plan(extraction);
        var issues = new ArrayList<ContractReviewIssue>();
        var citations = new ArrayList<ContractReviewCitation>();
        var warnings = new LinkedHashSet<ReasonCode>();
        if (extraction.clauses().isEmpty()) warnings.add(NO_CLAUSES);

        try (var calls = new ReviewCalls(properties, budget)) {
            var searches = search(items, asOfDate, calls);
            var results = calls.map(items, properties.getGenerationTimeout(), GENERATION_FAILED, (item, callBudget) ->
                    reviewOne(item, searches.get(item.query(asOfDate)), extraction, localFacts, asOfDate, checker, callBudget));
            for (int i = 0; i < items.size(); i++) {
                var result = results.get(i);
                var draft = result.error() == null ? result.value() : Draft.pending(items.get(i), result.error());
                issues.add(draft.issue());
                citations.addAll(draft.citations());
                if (draft.issue().unverifiedReasonCode() != null) warnings.add(draft.issue().unverifiedReasonCode());
            }
        }
        return new Result(issues, citations, List.copyOf(warnings), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    private Map<RagRetrievalRequest, Outcome<RagRetrievalResult>> search(List<ReviewItem> items, LocalDate date,
                                                                        ReviewCalls calls) {
        // Reserve article 17 before capping, skip boilerplate PARTIES/OTHER from evicting risk topics,
        // and prioritize high-risk statutory topics. Request equality deduplicates shared topics.
        var unique = new LinkedHashSet<RagRetrievalRequest>();
        items.stream().filter(i -> i.missing() != null).findFirst().ifPresent(i -> unique.add(i.query(date)));
        items.stream()
                .filter(i -> i.missing() == null && !i.topic().isLowPriorityBoilerplate())
                .sorted(Comparator.comparingInt(i -> i.topic().priority))
                .forEach(i -> unique.add(i.query(date)));
        var queries = unique.stream().limit(Math.min(12, properties.getMaxQueries())).toList();
        var results = calls.map(queries, properties.getRetrievalTimeout(), RETRIEVAL_FAILED, retrieval::retrieve);
        var searches = new LinkedHashMap<RagRetrievalRequest, Outcome<RagRetrievalResult>>();
        for (int i = 0; i < queries.size(); i++) searches.put(queries.get(i), results.get(i));
        return searches;
    }

    private Draft reviewOne(ReviewItem item, Outcome<RagRetrievalResult> search, ClauseExtractionResult extraction,
                            LocalFacts facts, LocalDate date, LegalValidityChecker checker, RequestBudget budget) {
        if (search == null) {
            return Draft.pending(item, item.missing() == null && item.topic().isLowPriorityBoilerplate()
                    ? INSUFFICIENT_EVIDENCE : QUERY_LIMIT);
        }
        if (search.error() != null) return Draft.pending(item, search.error());
        if (search.value().degraded()) {
            return Draft.pending(item, ReviewCalls.diagnostic(search.value().diagnosticCode(), RETRIEVAL_FAILED));
        }
        if (item.clause() != null && item.clause().extractionConfidence() < ReviewItem.MIN_CONFIDENCE) {
            return Draft.pending(item, LOW_CONFIDENCE);
        }
        var finding = RiskFinding.assess(item, extraction, facts);
        if (finding != null) {
            var evidence = ReviewEvidence.freeze(item, finding, search.value().hits(), date, checker, budget);
            if (evidence.error() != null) return Draft.pending(item, evidence.error());
            var request = RiskDecision.request(item, finding, evidence.citations(), date);
            if (budget.remainingMillis() == 0 || Thread.currentThread().isInterrupted()) return Draft.pending(item, TIMEOUT);
            var decision = RiskDecision.parse(generation.generate(request, budget));
            if (decision == null) return Draft.pending(item, INVALID_OUTPUT);
            if ("UNVERIFIED".equals(decision.level())) return Draft.pending(item, INSUFFICIENT_EVIDENCE);
            if (!finding.level().name().equals(decision.level())) return Draft.pending(item, UNSUPPORTED_CLAIM);

            List<ContractReviewCitation> used = new ArrayList<>();
            for (int number : decision.citationNos()) {
                var citation = evidence.citations().stream().filter(c -> c.citationNo() == number).findFirst();
                if (citation.isEmpty()) return Draft.pending(item, UNSUPPORTED_CLAIM);
                used.add(citation.get());
            }
            var issue = new ContractReviewIssue(item.issueId(), item.clauseId(), item.ruleId(), finding.level(),
                    VERIFIED, finding.reason(), decision.citationNos(), finding.suggestion(), null);
            return new Draft(issue, List.copyOf(used));
        }

        // Grounded LLM review fallback when deterministic regex did not match, strictly gated by BEFORE_MODEL checks.
        if (RiskFinding.shouldSkipLlm(item, facts)) return Draft.pending(item, INSUFFICIENT_EVIDENCE);
        var evidence = ReviewEvidence.freezeGrounded(item, search.value().hits(), date, checker, budget);
        if (evidence.error() != null || evidence.citations().isEmpty()) {
            return Draft.pending(item, evidence.error() == null ? INSUFFICIENT_EVIDENCE : evidence.error());
        }
        var request = RiskDecision.groundedRequest(item, facts, extraction.scope(), evidence.citations(), date);
        if (budget.remainingMillis() == 0 || Thread.currentThread().isInterrupted()) return Draft.pending(item, TIMEOUT);
        var decision = RiskDecision.parse(generation.generate(request, budget));
        if (decision == null) return Draft.pending(item, INVALID_OUTPUT);
        if ("UNVERIFIED".equals(decision.level()) || "MISSING".equals(decision.level())) {
            return Draft.pending(item, INSUFFICIENT_EVIDENCE);
        }
        Level level;
        try {
            level = Level.valueOf(decision.level());
        } catch (IllegalArgumentException ignored) {
            return Draft.pending(item, INVALID_OUTPUT);
        }
        List<ContractReviewCitation> used = new ArrayList<>();
        for (int number : decision.citationNos()) {
            var citation = evidence.citations().stream().filter(c -> c.citationNo() == number).findFirst();
            if (citation.isEmpty()) return Draft.pending(item, UNSUPPORTED_CLAIM);
            used.add(citation.get());
        }
        var issue = new ContractReviewIssue(item.issueId(), item.clauseId(), item.ruleId(), level,
                VERIFIED, "经结合现行有效法律条文核验。", decision.citationNos(), item.topic().followUp, null);
        return new Draft(issue, List.copyOf(used));
    }

    private record Draft(ContractReviewIssue issue, List<ContractReviewCitation> citations) {
        static Draft pending(ReviewItem item, ReasonCode reason) {
            return new Draft(item.pending(reason), List.of());
        }
    }
}
