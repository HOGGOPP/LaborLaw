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

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("(?<=。)[\\p{Zs}\\s]+|\\R+");
    private static final Pattern LEADING_ARTICLE = Pattern.compile(
            "^第" + NUMBER + "条(?:之" + NUMBER + ")?[\\p{Zs}\\s]*");
    private static final String INTERPRETATION_I = "最高人民法院关于审理劳动争议案件适用法律问题的解释（一）";
    private static final String INTERPRETATION_I_ART32_P2 =
            "企业停薪留职人员、未达到法定退休年龄的内退人员、下岗待岗人员"
                    + "以及企业经营性停产放长假人员，因与新的用人单位发生用工争议而提起诉讼的，人民法院应当按劳动关系处理。";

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
            if (!validHitShape(hit)) {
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
            String articleNo = article.group(1);
            List<Slice> candidates = candidates(hit, articleNo, paragraph, item, finding);
            if (candidates.isEmpty()) {
                error = AMBIGUOUS_PROVISION;
                continue;
            }
            boolean addedFromHit = false;
            for (Slice slice : candidates) {
                ContractReviewCitation citation;
                Verdict verdict;
                try {
                    citation = new ContractReviewCitation(first + i, hit.sourceTitle(), hit.sourceLabel(), articleNo,
                            slice.paragraphNo(), slice.quote(), hit.documentVersionId(), hit.effectiveFrom(), hit.score());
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
                    addedFromHit = true;
                    break;
                } else if (!addedFromHit && error == INSUFFICIENT_EVIDENCE) {
                    error = UNSUPPORTED_CLAIM;
                }
            }
        }
        return new ReviewEvidence(selected, selected.isEmpty() ? error : null);
    }

    static ReviewEvidence freezeGrounded(ReviewItem item, List<RagRetrievalHit> hits,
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
            if (!validHitShape(hit)) {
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
            String articleNo = article.group(1);
            List<Slice> candidates = candidates(hit, articleNo, paragraph, item, null);
            if (candidates.isEmpty()) {
                error = isInterpretationIArticle32(hit.sourceTitle(), articleNo)
                        ? REPEALED_PROVISION : AMBIGUOUS_PROVISION;
                continue;
            }
            for (Slice slice : candidates) {
                ContractReviewCitation citation;
                Verdict verdict;
                try {
                    citation = new ContractReviewCitation(first + i, hit.sourceTitle(), hit.sourceLabel(), articleNo,
                            slice.paragraphNo(), slice.quote(), hit.documentVersionId(), hit.effectiveFrom(), hit.score());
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
                } else {
                    selected.add(citation);
                    break;
                }
            }
        }
        return new ReviewEvidence(selected, selected.isEmpty() ? error : null);
    }

    private static boolean validHitShape(RagRetrievalHit hit) {
        return hit.chunkRefId() != null && hit.chunkRefId() > 0 && hit.documentVersionId() != null
                && hit.articleNo() != null && hit.sourceLabel() != null && hit.quote() != null
                && hit.quote().length() <= 2400 && hit.sourceTitle() != null && hit.sourceTitle().length() <= 200;
    }

    private record Slice(Integer paragraphNo, String quote) { }

    private static List<Slice> candidates(RagRetrievalHit hit, String articleNo, Integer paragraph,
                                          ReviewItem item, RiskFinding finding) {
        String raw = hit.quote().strip();
        if (paragraph != null) return List.of(new Slice(paragraph, raw));
        // Never emit paragraph 1 or an unsplit chunk for Interpretation (I) Art. 32.
        if (isInterpretationIArticle32(hit.sourceTitle(), articleNo)) {
            if (raw.contains(INTERPRETATION_I_ART32_P2)) {
                return List.of(new Slice(2, INTERPRETATION_I_ART32_P2));
            }
            return List.of();
        }
        String[] parts = PARAGRAPH_BREAK.split(raw);
        if (parts.length <= 1) {
            String stripped = LEADING_ARTICLE.matcher(raw).replaceFirst("").strip();
            return List.of(new Slice(null, stripped.isEmpty() ? raw : stripped));
        }
        List<Slice> slices = new ArrayList<>(parts.length);
        for (int idx = 0; idx < parts.length; idx++) {
            String text = parts[idx].strip();
            if (idx == 0) text = LEADING_ARTICLE.matcher(text).replaceFirst("").strip();
            if (!text.isEmpty()) slices.add(new Slice(idx + 1, text));
        }
        if (slices.isEmpty()) return List.of();
        if (finding != null || item.missing() != null) return slices;
        // Order slices by relevance to the clause + topic query so the best single paragraph is selected.
        String context = (item.clause() == null ? "" : item.clause().redactedExcerpt()) + " " + item.topic().query;
        slices.sort((a, b) -> Integer.compare(overlapScore(b.quote(), context), overlapScore(a.quote(), context)));
        return slices;
    }

    private static int overlapScore(String quote, String context) {
        int score = 0;
        for (int i = 0; i + 1 < quote.length(); i++) {
            String bigram = quote.substring(i, i + 2);
            if (!bigram.isBlank() && context.contains(bigram)) score++;
        }
        return score;
    }

    private static boolean isInterpretationIArticle32(String sourceTitle, String articleNo) {
        if (sourceTitle == null || articleNo == null) return false;
        String t = sourceTitle.strip().replace('(', '（').replace(')', '）');
        boolean isInterp1 = t.contains("解释（一）") || t.contains("司法解释资料一") || t.contains("explanation1");
        boolean isArt32 = articleNo.matches("第(?:三十二|32)条");
        return isInterp1 && isArt32;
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
