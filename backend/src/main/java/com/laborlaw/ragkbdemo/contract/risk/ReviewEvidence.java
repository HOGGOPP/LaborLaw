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
                if (!directParagraph(item, slice.quote())) continue;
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

    // A current, authentic hit can still answer a different question. Match the operative language
    // before giving the model a citation number. Publication independently checks the source and article.
    private static boolean directParagraph(ReviewItem item, String quote) {
        String s = item.clause().redactedExcerpt();
        return switch (item.topic()) {
            case PROBATION_LIMIT -> {
                if (s.matches(".*(?:仅|只|单独)约定试用期.*")) yield quote.contains("试用期不成立");
                if (RiskFinding.repeatedTrial(s)) yield quote.contains("只能约定一次试用期");
                if (RiskFinding.taskTerm(s) || s.matches(".*(?:录用|合同期(?:限)?为?)[一二两12]个?月.*"))
                    yield quote.contains("不得约定试用期");
                yield quote.contains("试用期不得超过");
            }
            case PENALTY -> s.contains("服务期") || s.contains("培训费")
                    ? quote.contains("违约金的数额不得超过") && quote.contains("培训费用")
                    : quote.contains("不得与劳动者约定由劳动者承担违约金");
            case TRAINING -> s.contains("专项") && quote.contains("专业技术培训") && quote.contains("约定服务期");
            case NON_COMPETE_LIMIT -> s.matches(".*(?:离职后|解除.{0,8}后|终止.{0,8}后).*")
                    && quote.contains("竞业限制期限") && quote.contains("不得超过");
            case NON_COMPETE_SCOPE -> quote.contains("竞业限制的人员限于");
            case NON_COMPETE_COMPENSATION -> quote.contains("竞业限制") && quote.contains("按月给予劳动者经济补偿");
            case CONFIDENTIALITY -> s.matches(".*(?:保守|不得泄露|承担保密).*") && quote.contains("约定保守用人单位的商业秘密");
            case SOCIAL_INSURANCE_WAIVER -> quote.contains("无需缴纳社会保险费") && quote.contains("无效");
            case SOCIAL_INSURANCE_PAYMENT -> s.matches(".*(?:缴费|缴纳|代扣).*") && quote.contains("按时足额缴纳社会保险费");
            case PAY_TERMS -> s.contains("支付") || s.contains("发放")
                    ? quote.contains("及时足额支付劳动报酬") || quote.contains("货币形式按月支付")
                    : s.matches(".*(?:约定不明|另议|另行协商).*") && quote.contains("重新协商");
            case WORK_CONTENT, WORK_LOCATION -> s.matches(".*(?:调整|变更|调岗).*") && quote.contains("变更劳动合同约定的内容");
            case WORKING_HOURS -> s.contains("加班") && quote.contains("安排加班的") && quote.contains("支付加班费");
            case LEAVE -> s.contains("连续工作") && quote.contains("享受带薪年休假");
            case LABOR_PROTECTION -> s.contains("防护用品") ? quote.contains("必要的劳动防护用品")
                    : s.matches(".*(?:违章指挥|冒险作业).*") && quote.contains("不视为违反劳动合同");
            case WORK_INJURY -> s.contains("工伤保险费") ? quote.contains("职工个人不缴纳工伤保险费")
                    : s.contains("停工留薪") ? quote.contains("原工资福利待遇不变")
                    : s.contains("发生工伤") && quote.contains("由该用人单位按照本条例");
            case LABOR_RELATIONSHIP -> quote.contains("按劳动关系处理") && quote.contains("停薪留职");
            case TERMINATION -> s.contains("协商一致") ? quote.contains("协商一致，可以解除劳动合同")
                    : s.contains("试用") && !s.contains("提前") ? quote.contains("用人单位在试用期解除劳动合同")
                    : s.matches(".*(?:提前|辞职).*") && quote.contains("提前三十日以书面形式通知");
            case DISPUTE_RESOLUTION -> s.contains("仲裁") && quote.contains("可以向劳动争议仲裁委员会申请仲裁");
            // Contract type alone cannot establish compliance of a negotiated term or renewal.
            case TERM, PROBATION_PAY, REQUIRED, OTHER -> false;
        };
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
        String context = (item.clause() == null ? "" : item.clause().redactedExcerpt()) + " " + item.queryText();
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
