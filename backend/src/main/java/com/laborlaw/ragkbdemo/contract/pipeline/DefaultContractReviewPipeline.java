package com.laborlaw.ragkbdemo.contract.pipeline;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.BUDGET_EXCEEDED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.DISABLED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.INVALID_REQUEST;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.PRIVACY_BLOCKED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.SERVICE_UNAVAILABLE;

@Service
@ConditionalOnProperty(prefix = "rag.contract-review", name = "enabled", havingValue = "true")
public final class DefaultContractReviewPipeline implements ContractReviewPipeline {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ContractReviewProperties properties;
    private final ContractPrivacyGuard privacy;
    private final ClauseExtractor extractor;
    private final ContractRiskReviewer reviewer;
    private final ContractComplianceAuditor auditor;
    private final LegalValidityChecker checker;
    private final Clock clock;

    @Autowired
    public DefaultContractReviewPipeline(ContractReviewProperties properties, ContractPrivacyGuard privacy,
                                         ClauseExtractor extractor, ContractRiskReviewer reviewer,
                                         ContractComplianceAuditor auditor, LegalValidityChecker checker) {
        this(properties, privacy, extractor, reviewer, auditor, checker, Clock.systemUTC());
    }

    public DefaultContractReviewPipeline(ContractReviewProperties properties, ContractPrivacyGuard privacy,
                                         ClauseExtractor extractor, ContractRiskReviewer reviewer,
                                         ContractComplianceAuditor auditor, LegalValidityChecker checker, Clock clock) {
        this.properties = properties;
        this.privacy = privacy;
        this.extractor = extractor;
        this.reviewer = reviewer;
        this.auditor = auditor;
        this.checker = checker;
        this.clock = clock;
    }

    @Override
    public ContractReviewReport review(ContractReviewRequest request) {
        if (!properties.isEnabled()) throw DISABLED.failure();
        RequestBudget budget = RequestBudget.start(properties.getTotalBudget());
        LocalDate asOfDate = LocalDate.ofInstant(clock.instant(), SHANGHAI);
        if (request == null) throw INVALID_REQUEST.failure();
        request.checkTextLimit(properties.getMaxTextCodePoints());

        String reviewId = UUID.randomUUID().toString();
        Duration finalizeTime = properties.getFinalizeBudget();
        Duration afterReview = properties.getAuditBudget().plus(finalizeTime);
        Duration afterExtraction = properties.getReviewBudget().plus(afterReview);
        try (var stages = new ReviewStages(budget)) {
            var extract = stages.start(properties.getExtractBudget(), afterExtraction);
            RedactedContractInput input = extract.call(() -> privacy.redact(request));
            if (input == null || input.scope() != request.scope()) throw PRIVACY_BLOCKED.failure();
            ClauseExtractionResult extraction = extract.call(() -> extractor.extract(input, budget));
            if (extraction == null || extraction.scope() != input.scope()) throw SERVICE_UNAVAILABLE.failure();

            var review = stages.start(properties.getReviewBudget(), afterReview);
            var draft = review.call(() -> reviewer.review(extraction, input.localFacts(), asOfDate, checker, budget));
            if (draft == null) throw SERVICE_UNAVAILABLE.failure();

            var audit = stages.start(properties.getAuditBudget(), finalizeTime);
            var report = audit.call(() -> auditor.audit(reviewId, asOfDate, extraction, draft, checker, budget));
            return stages.start(finalizeTime, Duration.ZERO)
                    .call(() -> publish(report, reviewId, asOfDate, input.scope()));
        }
    }

    // Only the auditor can supply a report. A draft is never an input to publication.
    private static ContractReviewReport publish(ContractReviewReport report, String reviewId, LocalDate date,
                                                ContractReviewRequest.Scope scope) {
        if (report == null || !reviewId.equals(report.reviewId()) || !date.equals(report.asOfDate())) {
            throw SERVICE_UNAVAILABLE.failure();
        }
        ReviewTrace.Stage audit = report.reviewTrace().stages().get(ReviewTrace.StageName.AUDIT.ordinal());
        if (audit.status() == ReviewTrace.StageStatus.FAILED || audit.status() == ReviewTrace.StageStatus.SKIPPED) {
            if (audit.reasonCode() == ReviewTrace.ReasonCode.TIMEOUT) throw BUDGET_EXCEEDED.failure();
            throw SERVICE_UNAVAILABLE.failure();
        }
        if (scope == ContractReviewRequest.Scope.EXCERPT
                && report.issues().stream().anyMatch(issue -> issue.level() == ContractReviewIssue.Level.MISSING)) {
            throw SERVICE_UNAVAILABLE.failure();
        }
        return report;
    }
}
