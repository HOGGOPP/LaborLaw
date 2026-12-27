package com.laborlaw.ragkbdemo.contract.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ContractReviewPropertiesTest {
    @EnableConfigurationProperties(ContractReviewProperties.class)
    static class Binding { }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void defaultsAreDisabledAndIndependentOfQa() {
        runner.withPropertyValues("rag.agent.enabled=true", "rag.ai.knowledge-index=legal_knowledge_index_v1")
                .run(context -> {
                    var p = context.getBean(ContractReviewProperties.class);
                    assertThat(p.isEnabled()).isFalse();
                    assertThat(p.getTargetIndex()).isEqualTo("legal_knowledge_index_v2");
                    assertThat(p.getMaxBodyBytes()).isEqualTo(131072);
                    assertThat(p.getMaxTextCodePoints()).isEqualTo(20000);
                    assertThat(p.getMaxConcurrency()).isEqualTo(2);
                    assertThat(p.getMaxQueries()).isEqualTo(12);
                    assertThat(p.getTotalBudget()).isEqualTo(Duration.ofSeconds(210));
                    assertThat(p.getExtractBudget()).isEqualTo(Duration.ofSeconds(35));
                    assertThat(p.getReviewBudget()).isEqualTo(Duration.ofSeconds(150));
                    assertThat(p.getAuditBudget()).isEqualTo(Duration.ofSeconds(20));
                    assertThat(p.getFinalizeBudget()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(p.getRetrievalTimeout()).isEqualTo(Duration.ofSeconds(12));
                    assertThat(p.getGenerationTimeout()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(p.getExtractBudget().plus(p.getReviewBudget()).plus(p.getAuditBudget())
                            .plus(p.getFinalizeBudget())).isEqualTo(p.getTotalBudget());
                    assertThat(p.isBudgetValid()).isTrue();
                });
    }

    @Test
    void bindsIndependentSwitchAndTighterLimits() {
        runner.withPropertyValues("rag.contract-review.enabled=true",
                        "rag.contract-review.target-index=legal_knowledge_index_v2",
                        "rag.contract-review.total-budget=90s", "rag.contract-review.review-budget=30s",
                        "rag.contract-review.max-concurrency=1", "rag.contract-review.max-queries=3",
                        "rag.contract-review.max-body-bytes=4096", "rag.contract-review.max-text-code-points=1000")
                .run(context -> {
                    var p = context.getBean(ContractReviewProperties.class);
                    assertThat(p.isEnabled()).isTrue();
                    assertThat(p.getTotalBudget()).isEqualTo(Duration.ofSeconds(90));
                    assertThat(p.getReviewBudget()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(p.getMaxConcurrency()).isOne();
                    assertThat(p.getMaxQueries()).isEqualTo(3);
                    assertThat(p.getMaxBodyBytes()).isEqualTo(4096);
                    assertThat(p.getMaxTextCodePoints()).isEqualTo(1000);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"target-index=legal_knowledge_index_v1", "total-budget=209s", "total-budget=211s",
            "extract-budget=0s", "review-budget=25s", "audit-budget=-1s", "finalize-budget=0s",
            "retrieval-timeout=13s", "generation-timeout=31s", "max-concurrency=3", "max-queries=13",
            "max-body-bytes=131073", "max-text-code-points=20001", "max-queries=0"})
    void rejectsIndexOverridesAndUnsafeBudgetsOrLimits(String setting) {
        runner.withPropertyValues("rag.contract-review." + setting)
                .run(context -> assertThat(context).hasFailed());
    }
}
