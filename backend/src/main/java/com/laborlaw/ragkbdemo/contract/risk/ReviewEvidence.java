package com.laborlaw.ragkbdemo.contract.risk;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrieval;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint.BEFORE_MODEL;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;

/** A separate immutable namespace for each item, even when the ranked hits came from one search. */
record ReviewEvidence(List<ContractReviewCitation> citations, ReasonCode error) {
    private static final String NUMBER = "[0-9零〇一二三四五六七八九十百千]+";
    private static final Pattern ARTICLE = Pattern.compile("(第" + NUMBER + "条(?:之" + NUMBER + ")?)(?:第" + NUMBER + "款)?");
    private static final Pattern PARAGRAPH = Pattern.compile("第(" + NUMBER + ")款");

    ReviewEvidence {
        citations = List.copyOf(citations);
    }

    static ReviewEvidence freeze(ReviewItem item, RiskFinding finding, List<RagRetrievalHit> hits,
                                 LocalDate date, LegalValidityChecker checker, RequestBudget budget) {
        List<ContractReviewCitation> selected = new ArrayList<>();
        var seen = new HashSet<Long>();
        ReasonCode error = INSUFFICIENT_EVIDENCE;
        int first = item.ordinal() * ContractRetrieval.TOP_K + 1;
        for (int i = 0; i < Math.min(hits.size(), ContractRetrieval.TOP_K); i++) {
            if (budget.remainingMillis() == 0 || Thread.currentThread().isInterrupted()) {
                return new ReviewEvidence(List.of(), TIMEOUT);
            }
            var hit = hits.get(i);
            if (hit.chunkRefId() == null || hit.chunkRefId() <= 0 || hit.documentVersionId() == null
                    || hit.articleNo() == null || hit.sourceLabel() == null || hit.quote() == null
                    || hit.quote().length() > 2400 || hit.sourceTitle() == null || hit.sourceTitle().length() > 200) {
                error = INVALID_VERSION;
                continue;
            }
            if (!seen.add(hit.chunkRefId())) continue;
            var article = ARTICLE.matcher(hit.articleNo().strip());
            Integer paragraph = paragraph(hit);
            if (!article.matches() || (paragraph != null && paragraph <= 0)) {
                error = AMBIGUOUS_PROVISION;
                continue;
            }
            ContractReviewCitation citation;
            Verdict verdict;
            try {
                citation = new ContractReviewCitation(first + i, hit.sourceTitle(), hit.sourceLabel(), article.group(1),
                        paragraph, hit.quote(), hit.documentVersionId(), hit.effectiveFrom(), hit.score());
                verdict = checker.check(citation, date, BEFORE_MODEL);
            } catch (ContractReviewErrorCode.Failure fatal) {
                throw fatal;
            } catch (RuntimeException ignored) {
                error = INVALID_VERSION;
                continue;
            }
            if (verdict != Verdict.VALID || hit.effectiveFrom().isAfter(date)
                    || (hit.effectiveTo() != null && hit.effectiveTo().isBefore(date))) {
                error = verdict == Verdict.REPEALED ? REPEALED_PROVISION
                        : verdict == Verdict.AMBIGUOUS ? AMBIGUOUS_PROVISION : INVALID_VERSION;
            } else if (finding.supports(citation)) {
                selected.add(citation);
            } else if (error == INSUFFICIENT_EVIDENCE) {
                error = UNSUPPORTED_CLAIM;
            }
        }
        return new ReviewEvidence(selected, selected.isEmpty() ? error : null);
    }

    // No paragraph metadata means whole article. Never infer a paragraph by slicing an untrusted hit.
    private static Integer paragraph(RagRetrievalHit hit) {
        var matcher = PARAGRAPH.matcher(hit.articleNo() + " " + hit.sourceLabel() + " " + hit.section());
        Integer result = null;
        while (matcher.find()) {
            String n = matcher.group(1);
            int value = n.matches("[1-9][0-9]{0,2}") ? Integer.parseInt(n)
                    : n.length() == 1 ? "零一二三四五六七八九十".indexOf(n) : -1;
            if (value <= 0 || result != null && result != value) return -1;
            result = value;
        }
        return result;
    }
}
