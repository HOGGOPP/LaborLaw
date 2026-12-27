package com.laborlaw.ragkbdemo.contract.audit;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport.Status;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.Stage;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.StageName;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.StageStatus;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.UNVERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;

/** Agent 3. All request data and citation mappings live only for the duration of audit(). */
public final class DefaultContractComplianceAuditor implements ContractComplianceAuditor {
    private final int slotsPerItem;

    public DefaultContractComplianceAuditor() {
        this(5);
    }

    /** Pass ContractRetrieval.TOP_K when wiring Agent 2 and Agent 3 together. */
    public DefaultContractComplianceAuditor(int slotsPerItem) {
        if (slotsPerItem < 1) throw new IllegalArgumentException("invalid citation range");
        this.slotsPerItem = slotsPerItem;
    }

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z][A-Za-z0-9._-]{0,95}");
    private static final Pattern SERVER_ID = Pattern.compile(
            "(?i)[0-9A-HJKMNP-TV-Z]{26}|[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)\\d{7}|1[3-9]\\d[ -]?\\d{4}[ -]?\\d{4}|\\d{4}(?:[ -]\\d{4}){2}"
                    + "|[\\w.+-]@[\\w.-]|[¥￥]\\s*\\d"
                    + "|(?:工资|薪资|月薪|年薪|报酬|薪酬|底薪|奖金|津贴|补贴|金额)[^,。;]{0,8}"
                    + "[\\d一二三四五六七八九十百千万]+(?:[.,]\\d+)?\\s*(?:元|万|块|人民币)"
                    + "|\\d[\\d,.]*\\s*(?:元|万|块|人民币)|(?:月薪|年薪|底薪|工资|薪资)\\D{0,4}\\d{3,}"
                    + "|(?:姓名|身份证号|手机号|银行卡号|住址|地址|账户|账号|甲方|乙方)\\s*:\\s*[\\p{IsHan}\\da-z]"
                    + "|kb_|chunk[-_]?ref|ingestion[-_]?job|(?:document(?:[-_]?version)?|legacy|doc|chunk|db)[-_]?id");

    @Override
    public ContractReviewReport audit(String reviewId, LocalDate asOfDate, ClauseExtractionResult extraction,
                                      ContractRiskReviewer.Result review, LegalValidityChecker checker,
                                      RequestBudget budget) {
        long started = System.nanoTime();
        AuditEvidence.requireTime(budget);
        if (reviewId == null || !SERVER_ID.matcher(reviewId).matches()) checkId(reviewId);
        Map<String, ContractClause> clauses = new LinkedHashMap<>();
        for (ContractClause clause : extraction.clauses()) {
            checkId(clause.clauseId());
            checkText(clause.title());
            checkText(clause.redactedExcerpt());
            if (clauses.putIfAbsent(clause.clauseId(), clause) != null) {
                throw ContractReviewErrorCode.INTERNAL_ERROR.failure();
            }
        }
        Map<String, MandatoryKey> candidates = new HashMap<>();
        if (extraction.scope() == Scope.FULL && !clauses.isEmpty()) {
            for (MandatoryKey key : extraction.missingCandidates()) candidates.put("MISSING_" + key.name(), key);
        }

        AuditEvidence evidence = new AuditEvidence(extraction, slotsPerItem, review, checker, asOfDate, budget);
        Map<IssueKey, Finding> unique = new LinkedHashMap<>();
        ReasonCode extractReason = clauses.isEmpty() ? NO_CLAUSES : first(extraction.warnings());
        ReasonCode auditReason = null;
        ReasonCode reviewReason = first(review.warnings());
        Set<String> pendingClauses = new HashSet<>(clauses.keySet());
        Set<String> pendingCandidates = new HashSet<>(candidates.keySet());
        for (ContractReviewIssue issue : review.issues()) {
            AuditEvidence.requireTime(budget);
            ContractClause clause = clauses.get(issue.clauseId());
            MandatoryKey missing = candidates.get(issue.ruleId());
            if (issue.clauseId() == null ? missing == null : clause == null || issue.ruleId().startsWith("MISSING_")) {
                // The public schema cannot represent a dangling clause or a missing item in EXCERPT.
                auditReason = INVALID_OUTPUT;
                continue;
            }
            checkId(issue.ruleId());
            pendingClauses.remove(issue.clauseId());
            pendingCandidates.remove(issue.ruleId());
            DirectSupport topic = clause == null ? null : DirectSupport.forClause(clause, issue.ruleId());
            ReasonCode rejection;
            if (issue.verificationStatus() == UNVERIFIED) {
                rejection = issue.unverifiedReasonCode();
                if (reviewReason == null) reviewReason = rejection;
            } else if (clause != null && clause.extractionConfidence() < 0.8) {
                rejection = LOW_CONFIDENCE;
            } else if (missing != null && extractReason != null) {
                // A partial extraction cannot establish that an item is absent from the whole contract.
                rejection = extractReason;
            } else if (missing != null && DirectSupport.alreadyPresent(missing, clauses.values())) {
                rejection = UNSUPPORTED_CLAIM;
            } else {
                rejection = evidence.bind(issue, topic, missing);
            }
            if (issue.verificationStatus() == VERIFIED && rejection != null && auditReason == null) {
                auditReason = rejection;
            }
            unique.merge(new IssueKey(issue.clauseId(), issue.ruleId()),
                    new Finding(issue, topic, missing, rejection), Finding::preferVerified);
        }

        AuditEvidence.Publication publication = evidence.new Publication();
        List<ContractReviewIssue> issues = new ArrayList<>();
        int risks = 0, missing = 0, passes = 0, unverified = 0;
        Level strongest = null;
        for (Finding finding : unique.values()) {
            ContractReviewIssue issue = finding.publish("i" + (issues.size() + 1), publication);
            issues.add(issue);
            if (issue.verificationStatus() == UNVERIFIED) {
                unverified++;
                continue;
            }
            if (strongest == null || issue.level().compareTo(strongest) < 0) strongest = issue.level();
            switch (issue.level()) {
                case MISSING -> missing++;
                case PASS -> passes++;
                default -> risks++;
            }
        }

        int uncovered = pendingClauses.size() + pendingCandidates.size();
        if (uncovered > 0 && reviewReason == null) reviewReason = INSUFFICIENT_EVIDENCE;
        if (extraction.scope() == Scope.EXCERPT && strongest == Level.PASS && auditReason == null) {
            // A completed all-pass report must expose PASS in the frozen schema. A fragment cannot do so.
            auditReason = INSUFFICIENT_EVIDENCE;
        }
        boolean partial = extractReason != null || reviewReason != null || auditReason != null || unverified > 0;
        Status status = strongest == null ? Status.INSUFFICIENT : partial ? Status.PARTIAL : Status.COMPLETED;
        if (status == Status.PARTIAL && strongest == Level.PASS) strongest = null;

        List<ContractReviewCitation> citations = publication.citations();
        for (ContractReviewCitation citation : citations) {
            checkText(citation.sourceTitle());
            checkText(citation.quote());
        }
        int verified = issues.size() - unverified;
        ReviewTrace trace = new ReviewTrace(status == Status.PARTIAL, List.of(
                stage(StageName.EXTRACT, extraction.elapsedMs(), 1, clauses.size(), extractReason),
                stage(StageName.REVIEW, review.elapsedMs(), clauses.size() + extraction.missingCandidates().size(),
                        review.issues().size(), reviewReason),
                stage(StageName.AUDIT, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                        review.issues().size(), verified, auditReason)),
                citations.stream().map(ContractReviewCitation::citationNo).toList());

        String summary = (extraction.scope() == Scope.FULL ? "全文审查" : "仅审查所提供片段")
                + "，已核验风险 " + risks + " 项，缺失必备项 " + missing + " 项，通过 " + passes
                + " 项，待核实 " + unverified + " 项。";
        if (uncovered > 0) summary += "另有 " + uncovered + " 项尚未审查。";
        summary += switch (status) {
            case INSUFFICIENT -> "证据不足，无法作出结论。";
            case PARTIAL -> "审查范围或证据有限，无法判断整份合同是否合规。";
            case COMPLETED -> "";
        };
        ContractReviewReport report = new ContractReviewReport(reviewId, asOfDate, status, strongest, summary,
                extraction.clauses(), issues, citations, ContractReviewReport.DISCLAIMER, trace);
        AuditEvidence.requireTime(budget);
        return report;
    }

    private record IssueKey(String clauseId, String ruleId) { }

    private record Finding(ContractReviewIssue issue, DirectSupport topic, MandatoryKey missing, ReasonCode rejection) {
        Finding preferVerified(Finding other) {
            if (other.rejection != null) return this;
            if (rejection != null || other.issue.level().compareTo(issue.level()) < 0) return other;
            return this;
        }

        ContractReviewIssue publish(String id, AuditEvidence.Publication publication) {
            if (rejection != null) {
                // Frozen API requires a non-null placeholder. It is excluded from every level and risk calculation.
                return new ContractReviewIssue(id, issue.clauseId(), issue.ruleId(),
                        missing == null ? Level.LOW : Level.MISSING, UNVERIFIED,
                        limitation(rejection), List.of(), "请补充相关材料并核对现行法律依据。", rejection);
            }
            String reason;
            String suggestion;
            if (missing != null) {
                reason = "全文未见关于" + DirectSupport.mandatorySubject(missing) + "的必备约定。";
                suggestion = "请补充该项约定并由双方确认。";
            } else if (issue.level() == Level.PASS) {
                reason = topic.subject + "在本次核验范围内符合所引规定。";
                suggestion = "保留相关约定及证明材料，变更时重新核对。";
            } else {
                reason = topic.subject + "约定存在与所引规定不一致的风险。";
                suggestion = topic.suggestion;
            }
            return new ContractReviewIssue(id, issue.clauseId(), issue.ruleId(), issue.level(), VERIFIED, reason,
                    publication.publish(issue), suggestion, null);
        }

        private static String limitation(ReasonCode reason) {
            return switch (reason) {
                case REPEALED_PROVISION -> "引用的规定已废止，无法据此核实。";
                case AMBIGUOUS_PROVISION -> "引文所属条款不明确，无法核实。";
                case INVALID_VERSION -> "无法确认所引法律版本及原文的有效性。";
                case INVALID_OUTPUT, UNSUPPORTED_CLAIM -> "未找到能直接支持本项判断的可信引文。";
                case TIMEOUT, QUERY_LIMIT, RETRIEVAL_FAILED, GENERATION_FAILED, AUDIT_FAILED -> "本项审查未完成。";
                default -> "现有材料不足，尚待核实。";
            };
        }
    }

    private static ReasonCode first(List<ReasonCode> warnings) {
        return warnings.isEmpty() ? null : warnings.get(0);
    }

    private static Stage stage(StageName name, long ms, int input, int output, ReasonCode reason) {
        return new Stage(name, reason == null ? StageStatus.COMPLETED : StageStatus.PARTIAL, ms, input, output, reason);
    }

    private static void checkId(String value) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw ContractReviewErrorCode.PRIVACY_BLOCKED.failure();
        }
        checkText(value);
    }

    private static void checkText(String value) {
        if (UNSAFE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).find()) {
            throw ContractReviewErrorCode.PRIVACY_BLOCKED.failure();
        }
    }
}
