package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;

/** Final, audited public result. Candidate IDs and evidence numbers cannot escape the audit boundary. */
public record ContractReviewReport(String reviewId, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate asOfDate,
                                   Status status, Level overallLevel, String summary, List<ContractClause> clauses,
                                   List<ContractReviewIssue> issues, List<ContractReviewCitation> citations,
                                   String disclaimer, @JsonProperty("review_trace") ReviewTrace reviewTrace) {
    public enum Status { COMPLETED, PARTIAL, INSUFFICIENT }

    public static final String DISCLAIMER = "本报告仅供参考，不构成正式法律意见。";

    public ContractReviewReport {
        Objects.requireNonNull(asOfDate, "asOfDate");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(reviewTrace, "reviewTrace");
        if (reviewId == null || reviewId.isBlank() || summary == null || summary.isBlank()
                || !DISCLAIMER.equals(disclaimer)) {
            throw new IllegalArgumentException("invalid report header or disclaimer");
        }
        clauses = List.copyOf(clauses);
        issues = List.copyOf(issues);
        citations = List.copyOf(citations);
        validateReferences(clauses, issues, citations, reviewTrace);
        validateOutcome(status, overallLevel, issues, reviewTrace);
    }

    private static void validateReferences(List<ContractClause> clauses, List<ContractReviewIssue> issues,
                                           List<ContractReviewCitation> citations, ReviewTrace trace) {
        Set<String> clauseIds = new HashSet<>();
        for (ContractClause clause : clauses) {
            if (!clauseIds.add(clause.clauseId())) throw new IllegalArgumentException("duplicate clause ID");
        }
        Set<String> issueIds = new HashSet<>();
        Set<Integer> referenced = new LinkedHashSet<>();
        for (ContractReviewIssue issue : issues) {
            if (!issueIds.add(issue.issueId()) || (issue.clauseId() != null && !clauseIds.contains(issue.clauseId()))) {
                throw new IllegalArgumentException("duplicate issue ID or unknown clause");
            }
            referenced.addAll(issue.citationNos());
        }
        List<Integer> published = citations.stream().map(ContractReviewCitation::citationNo).toList();
        if (!trace.publicCitationNos().equals(published) || !List.copyOf(referenced).equals(published)) {
            throw new IllegalArgumentException("issue, citation and trace numbers disagree");
        }
    }

    private static void validateOutcome(Status status, Level overallLevel, List<ContractReviewIssue> issues,
                                        ReviewTrace trace) {
        Level strongest = issues.stream().filter(i -> i.verificationStatus() == VERIFIED)
                .map(ContractReviewIssue::level).min(Level::compareTo).orElse(null);
        if (strongest != null && trace.stages().stream().anyMatch(s ->
                s.status() == ReviewTrace.StageStatus.FAILED || s.status() == ReviewTrace.StageStatus.SKIPPED)) {
            throw new IllegalArgumentException("verified findings require all three review stages");
        }
        boolean incomplete = issues.stream().anyMatch(i -> i.verificationStatus() != VERIFIED)
                || trace.stages().stream().anyMatch(s -> s.status() != ReviewTrace.StageStatus.COMPLETED);
        Status expected = strongest == null ? Status.INSUFFICIENT : incomplete ? Status.PARTIAL : Status.COMPLETED;
        // Never advertise a clean bill of health when an outstanding check is unresolved.
        if (expected == Status.PARTIAL && strongest == Level.PASS) strongest = null;
        if (status != expected || trace.partial() != (status == Status.PARTIAL) || overallLevel != strongest) {
            throw new IllegalArgumentException("report status, level and trace must agree with verified findings");
        }
    }

    @Override
    public String toString() { return "ContractReviewReport[status=" + status + "]"; }
}
