package com.laborlaw.ragkbdemo.contract.pipeline;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.*;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.EXCERPT;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.StageName.*;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.StageStatus.COMPLETED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultContractReviewPipelineTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 28);
    private static final ContractReviewRequest REQUEST = new ContractReviewRequest("client", "原文哨兵98765", EXCERPT, "CN");
    private static final RedactedContractInput INPUT = new RedactedContractInput("已脱敏", EXCERPT,
            List.of(new RedactedContractInput.Paragraph(0, 0, 3)),
            new RedactedContractInput.LocalFacts(12, null, null, null, new BigDecimal("98765"), null),
            new RedactedContractInput.PrivacyAudit(1, true));
    private static final ClauseExtractionResult EXTRACTION =
            new ClauseExtractionResult(List.of(), List.of(), List.of(), EXCERPT, 1);
    private static final ContractRiskReviewer.Result DRAFT =
            new ContractRiskReviewer.Result(List.of(), List.of(), List.of(), 1);

    private final ContractReviewProperties properties = new ContractReviewProperties();
    private final ContractPrivacyGuard privacy = mock(ContractPrivacyGuard.class);
    private final ClauseExtractor extractor = mock(ClauseExtractor.class);
    private final ContractRiskReviewer reviewer = mock(ContractRiskReviewer.class);
    private final ContractComplianceAuditor auditor = mock(ContractComplianceAuditor.class);
    private final LegalValidityChecker checker = mock(LegalValidityChecker.class);
    private final Clock clock = mock(Clock.class);
    private final DefaultContractReviewPipeline pipeline =
            new DefaultContractReviewPipeline(properties, privacy, extractor, reviewer, auditor, checker, clock);

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-27T16:00:00Z"));
        when(privacy.redact(REQUEST)).thenReturn(INPUT);
        when(extractor.extract(any(), any())).thenReturn(EXTRACTION);
        when(reviewer.review(any(), any(), any(), any(), any())).thenReturn(DRAFT);
    }

    @Test
    void disabledPrecedesEvenValidationAndTheClock() {
        properties.setEnabled(false);
        assertFailure(() -> pipeline.review(null), DISABLED);
        assertFailure(() -> pipeline.review(REQUEST), DISABLED);
        verifyNoInteractions(clock, privacy, extractor, reviewer, auditor, checker);
    }

    @Test
    void checksTheTextLimitForDirectCallers() {
        properties.setMaxTextCodePoints(1);
        assertFailure(() -> pipeline.review(REQUEST), TEXT_TOO_LONG);
        verifyNoInteractions(privacy, extractor, reviewer, auditor, checker);
    }

    @Test
    void onlyAuditedOutputIsPublishedWithOneBudgetCheckerAndShanghaiDate() {
        when(auditor.audit(any(), any(), any(), any(), any(), any()))
                .thenAnswer(call -> report(call.getArgument(0), call.getArgument(1), COMPLETED, null));
        var result = pipeline.review(REQUEST);
        var budget = ArgumentCaptor.forClass(RequestBudget.class);
        var order = inOrder(clock, privacy, extractor, reviewer, auditor);
        order.verify(clock).instant();
        order.verify(privacy).redact(same(REQUEST));
        order.verify(extractor).extract(same(INPUT), budget.capture());
        order.verify(reviewer).review(same(EXTRACTION), same(INPUT.localFacts()), eq(DATE), same(checker),
                same(budget.getValue()));
        order.verify(auditor).audit(eq(result.reviewId()), eq(DATE), same(EXTRACTION), same(DRAFT),
                same(checker), same(budget.getValue()));
        verifyNoMoreInteractions(clock, privacy, extractor, reviewer, auditor);
        assertThat(result.asOfDate()).isEqualTo(DATE);
        assertThat(result.status()).isEqualTo(ContractReviewReport.Status.INSUFFICIENT);
        assertThat(result.reviewId()).isNotEqualTo(REQUEST.clientRequestId());
        assertThat(pipeline.review(REQUEST).reviewId()).isNotEqualTo(result.reviewId());
    }

    @Test
    void noSafeRedactionStopsBeforeExtraction() {
        when(privacy.redact(REQUEST)).thenReturn(null);
        assertFailure(() -> pipeline.review(REQUEST), PRIVACY_BLOCKED);
        verifyNoInteractions(extractor, reviewer, auditor, checker);
    }

    @Test
    void indexMismatchStopsBeforeAuditAndDropsEvenSuppressedProviderDetails() {
        var failure = INDEX_MISMATCH.failure();
        failure.addSuppressed(new RuntimeException(REQUEST.text()));
        when(reviewer.review(any(), any(), any(), any(), any())).thenThrow(failure);
        assertFailure(() -> pipeline.review(REQUEST), INDEX_MISMATCH);
        verifyNoInteractions(auditor);
    }

    @Test
    void publicationRequiresTheCurrentAuditAndCorrectIdentityAndDate() {
        when(auditor.audit(any(), any(), any(), any(), any(), any()))
                .thenReturn(null, report("other", DATE, COMPLETED, null))
                .thenAnswer(call -> report(call.getArgument(0), DATE.minusDays(1), COMPLETED, null))
                .thenAnswer(call -> report(call.getArgument(0), DATE, ReviewTrace.StageStatus.FAILED,
                        ReviewTrace.ReasonCode.AUDIT_FAILED))
                .thenAnswer(call -> report(call.getArgument(0), DATE, ReviewTrace.StageStatus.SKIPPED,
                        ReviewTrace.ReasonCode.TIMEOUT))
                .thenThrow(new IllegalStateException(REQUEST.text()));
        for (int i = 0; i < 4; i++) assertFailure(() -> pipeline.review(REQUEST), SERVICE_UNAVAILABLE);
        assertFailure(() -> pipeline.review(REQUEST), BUDGET_EXCEEDED);
        assertFailure(() -> pipeline.review(REQUEST), INTERNAL_ERROR);
    }

    @Test
    void totalDeadlineReservesAllLaterStagesEvenWhenItHasMinutesLeft() {
        properties.setExtractBudget(Duration.ofMillis(10));
        properties.setTotalBudget(properties.getExtractBudget().plus(properties.getReviewBudget())
                .plus(properties.getAuditBudget()).plus(properties.getFinalizeBudget()));
        when(clock.instant()).thenAnswer(call -> {
            Thread.sleep(20);
            return Instant.EPOCH;
        });
        assertThat(properties.isBudgetValid()).isTrue();
        assertFailure(() -> pipeline.review(REQUEST), BUDGET_EXCEEDED);
        verifyNoInteractions(privacy, extractor, reviewer, auditor);
    }

    @Test
    void callerInterruptionCancelsWorkAndPreservesTheInterruptFlag() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        when(privacy.redact(REQUEST)).thenAnswer(call -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                return INPUT;
            } finally {
                stopped.countDown();
            }
        });
        var task = new FutureTask<>(() -> {
            assertFailure(() -> pipeline.review(REQUEST), BUDGET_EXCEEDED);
            return Thread.currentThread().isInterrupted();
        });
        var caller = new Thread(task);
        caller.start();
        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            caller.interrupt();
        }
        assertThat(task.get(2, TimeUnit.SECONDS)).isTrue();
        assertThat(stopped.await(2, TimeUnit.SECONDS)).isTrue();
        verifyNoInteractions(extractor, reviewer, auditor);
    }

    enum Blocked { PRIVACY, EXTRACTION, REVIEW, AUDIT }

    @ParameterizedTest
    @EnumSource(Blocked.class)
    void stageTimeoutInterruptsAndReleasesTheWorkerWithoutStartingTheNextStage(Blocked blocked) throws Exception {
        var thread = new AtomicReference<Thread>();
        var interrupted = new CountDownLatch(1);
        Answer<Object> stall = call -> {
            thread.set(Thread.currentThread());
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return null;
        };
        Duration timeout = Duration.ofMillis(250);
        switch (blocked) {
            case PRIVACY -> {
                properties.setExtractBudget(timeout);
                doAnswer(stall).when(privacy).redact(any());
            }
            case EXTRACTION -> {
                properties.setExtractBudget(timeout);
                doAnswer(stall).when(extractor).extract(any(), any());
            }
            case REVIEW -> {
                properties.setReviewBudget(timeout);
                properties.setRetrievalTimeout(timeout);
                properties.setGenerationTimeout(timeout);
                doAnswer(stall).when(reviewer).review(any(), any(), any(), any(), any());
            }
            case AUDIT -> {
                properties.setAuditBudget(timeout);
                doAnswer(stall).when(auditor).audit(any(), any(), any(), any(), any(), any());
            }
        }
        assertThat(properties.isBudgetValid()).isTrue();
        assertFailure(() -> pipeline.review(REQUEST), BUDGET_EXCEEDED);
        assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
        thread.get().join(2000);
        assertThat(thread.get().isAlive()).isFalse();
        if (blocked == Blocked.PRIVACY) verifyNoInteractions(extractor);
        if (blocked == Blocked.PRIVACY || blocked == Blocked.EXTRACTION) verifyNoInteractions(reviewer);
        if (blocked != Blocked.AUDIT) verifyNoInteractions(auditor);
    }

    private static void assertFailure(Runnable call, ContractReviewErrorCode code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(Failure.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure).hasMessage(code.message()).hasNoCause().hasNoSuppressedExceptions();
        });
    }

    private static ContractReviewReport report(String id, LocalDate date, ReviewTrace.StageStatus audit,
                                                ReviewTrace.ReasonCode reason) {
        var trace = new ReviewTrace(false, List.of(
                new ReviewTrace.Stage(EXTRACT, COMPLETED, 1, 1, 0, null),
                new ReviewTrace.Stage(REVIEW, COMPLETED, 1, 0, 0, null),
                new ReviewTrace.Stage(AUDIT, audit, 1, 0, 0, reason)), List.of());
        return new ContractReviewReport(id, date, ContractReviewReport.Status.INSUFFICIENT, null,
                "无可核验的条款。", List.of(), List.of(), List.of(), ContractReviewReport.DISCLAIMER, trace);
    }
}
