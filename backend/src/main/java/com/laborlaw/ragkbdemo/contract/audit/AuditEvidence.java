package com.laborlaw.ragkbdemo.contract.audit;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint.BEFORE_PUBLICATION;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;

/** Request-local draft index. A number alone is never sufficient proof of support. */
final class AuditEvidence {
    // Agent 2 ReviewItem.plan and ReviewEvidence.freeze reserve TOP_K slots for every item,
    // including failed ones. Packages C and D compile independently on the frozen API.
    private final int slotsPerItem;
    private final ClauseExtractionResult extraction;
    private final Map<Integer, ContractReviewCitation> draft = new LinkedHashMap<>();
    private final Map<ContractReviewCitation, Verdict> validity;
    private final LocalDate date;

    AuditEvidence(ClauseExtractionResult extraction, int slotsPerItem, ContractRiskReviewer.Result review,
                  LegalValidityChecker checker, LocalDate date, RequestBudget budget) {
        this.extraction = extraction;
        this.slotsPerItem = slotsPerItem;
        this.date = date;
        Set<Integer> used = new HashSet<>();
        for (ContractReviewIssue issue : review.issues()) {
            if (issue.verificationStatus() != VERIFIED) continue;
            for (int no : issue.citationNos()) {
                if (belongsTo(issue, no)) used.add(no);
            }
        }
        Set<Integer> ambiguous = new HashSet<>();
        for (ContractReviewCitation citation : review.citations()) {
            int no = citation.citationNo();
            if (used.contains(no) && draft.putIfAbsent(no, citation) != null) ambiguous.add(no);
        }
        ambiguous.forEach(draft::remove);
        requireTime(budget);
        if (checker instanceof ParagraphValidityChecker gate) {
            validity = gate.checkAll(draft.values(), date, BEFORE_PUBLICATION);
        } else {
            validity = new HashMap<>();
            for (ContractReviewCitation citation : draft.values()) {
                requireTime(budget);
                try {
                    Verdict verdict = checker.check(citation, date, BEFORE_PUBLICATION);
                    validity.put(citation, verdict == null ? Verdict.UNKNOWN : verdict);
                } catch (ContractReviewErrorCode.Failure failure) {
                    throw failure;
                } catch (RuntimeException unavailable) {
                    validity.put(citation, Verdict.UNKNOWN);
                }
            }
        }
        requireTime(budget);
    }

    static void requireTime(RequestBudget budget) {
        if (budget.remainingMillis() < 1) throw ContractReviewErrorCode.BUDGET_EXCEEDED.failure();
    }

    /** Derive the owner from the original plan, never from issue order or the first claimant. */
    private boolean belongsTo(ContractReviewIssue issue, int no) {
        if (no <= 0) return false;
        int index = (no - 1) / slotsPerItem;
        if (index < extraction.clauses().size()) {
            return extraction.clauses().get(index).clauseId().equals(issue.clauseId());
        }
        int missing = index - extraction.clauses().size();
        return issue.clauseId() == null && missing < extraction.missingCandidates().size()
                && issue.ruleId().equals("MISSING_" + extraction.missingCandidates().get(missing).name());
    }

    ReasonCode bind(ContractReviewIssue issue, DirectSupport topic, ContractClause.MandatoryKey missing) {
        if (issue.citationNos().isEmpty()) return INSUFFICIENT_EVIDENCE;
        Set<Integer> seen = new HashSet<>();
        for (int no : issue.citationNos()) {
            ContractReviewCitation citation = draft.get(no);
            if (!belongsTo(issue, no) || !seen.add(no) || citation == null) return INVALID_OUTPUT;
            Verdict verdict = validity.getOrDefault(citation, Verdict.UNKNOWN);
            if (verdict == Verdict.VALID) verdict = LegalProvisions.repeal(citation, date);
            if (verdict != Verdict.VALID) {
                return switch (verdict) {
                    case REPEALED -> REPEALED_PROVISION;
                    case AMBIGUOUS -> AMBIGUOUS_PROVISION;
                    default -> INVALID_VERSION;
                };
            }
            if (LegalProvisions.article(citation.articleNo()) < 1 || citation.effectiveDate().isAfter(date)) {
                return INVALID_VERSION;
            }
            boolean supports = missing != null ? DirectSupport.supportsMissing(missing, citation)
                    : topic != null && topic.supports(issue.ruleId(), citation,
                            extraction.clauses().get((no - 1) / slotsPerItem).redactedExcerpt());
            if (!supports) return UNSUPPORTED_CLAIM;
        }
        return null;
    }

    private record EvidenceKey(long version, int article, Integer paragraph, String quote) { }

    final class Publication {
        private final Map<EvidenceKey, Integer> numbers = new HashMap<>();
        private final Map<Long, Long> publicVersions = new HashMap<>();
        private final List<ContractReviewCitation> published = new ArrayList<>();

        List<Integer> publish(ContractReviewIssue issue) {
            Set<Integer> references = new LinkedHashSet<>();
            for (int no : issue.citationNos()) {
                ContractReviewCitation c = draft.get(no);
                EvidenceKey key = new EvidenceKey(c.documentVersionId(), LegalProvisions.article(c.articleNo()),
                        c.paragraphNo(), c.quote());
                references.add(numbers.computeIfAbsent(key, ignored -> {
                    int next = published.size() + 1;
                    String title = LegalProvisions.title(c.sourceTitle());
                    String article = c.articleNo().strip();
                    if (!article.startsWith("第")) article = "第" + key.article() + "条";
                    String label = title + article + (c.paragraphNo() == null ? "" : "第" + c.paragraphNo() + "款");
                    // Use the trusted PK for lookups and dedup only. Version identifiers are local to this report.
                    long version = publicVersions.computeIfAbsent(key.version(), id -> publicVersions.size() + 1L);
                    // Match the four-decimal display precision. Do not expose long digit strings from
                    // floating-point rank fusion in a redacted report. Ranking still uses the original score.
                    double score = BigDecimal.valueOf(c.relevanceScore()).setScale(4, RoundingMode.HALF_UP).doubleValue();
                    published.add(new ContractReviewCitation(next, title, label, article, c.paragraphNo(),
                            c.quote(), version, c.effectiveDate(), score));
                    return next;
                }));
            }
            return List.copyOf(references);
        }

        List<ContractReviewCitation> citations() {
            return List.copyOf(published);
        }
    }
}
