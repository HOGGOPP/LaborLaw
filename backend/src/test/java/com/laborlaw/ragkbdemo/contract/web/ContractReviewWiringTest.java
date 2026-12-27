package com.laborlaw.ragkbdemo.contract.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.contract.pipeline.DefaultContractReviewPipeline;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ContractReviewWiringTest {
    @EnableConfigurationProperties(ContractReviewProperties.class)
    @Import({ContractReviewController.class, ContractReviewExceptionHandler.class, DefaultContractReviewPipeline.class})
    static class ReviewBeans { }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ReviewBeans.class)
            .withBean(ObjectMapper.class, ObjectMapper::new);

    @Test
    void defaultOffCanServeTheDisabledEnvelopeWithoutAnyAgentBeans() {
        runner.run(context -> assertThat(context).hasSingleBean(ContractReviewController.class)
                .hasSingleBean(ContractReviewExceptionHandler.class).doesNotHaveBean(ContractReviewPipeline.class));
    }

    @Test
    void enablingWiresExactlyOnePipelineWithoutProbingAnyDependencies() {
        var privacy = mock(ContractPrivacyGuard.class);
        var extractor = mock(ClauseExtractor.class);
        var reviewer = mock(ContractRiskReviewer.class);
        var auditor = mock(ContractComplianceAuditor.class);
        var checker = mock(LegalValidityChecker.class);
        runner.withPropertyValues("rag.contract-review.enabled=true")
                .withBean(ContractPrivacyGuard.class, () -> privacy)
                .withBean(ClauseExtractor.class, () -> extractor)
                .withBean(ContractRiskReviewer.class, () -> reviewer)
                .withBean(ContractComplianceAuditor.class, () -> auditor)
                .withBean(LegalValidityChecker.class, () -> checker)
                .run(context -> assertThat(context).hasSingleBean(ContractReviewPipeline.class));
        verifyNoInteractions(privacy, extractor, reviewer, auditor, checker);
    }
}
