package com.laborlaw.ragkbdemo.contract.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** Review-only limits. A deployment can tighten capacity without changing the QA configuration. */
@Component
@Validated
@ConfigurationProperties(prefix = "rag.contract-review")
public class ContractReviewProperties {
    public static final String TARGET_INDEX = "legal_knowledge_index_v2";
    public static final int MAX_BODY_BYTES = 128 * 1024;
    public static final int MAX_TEXT_CODE_POINTS = 20_000;

    private boolean enabled = false;
    private Duration totalBudget = Duration.ofSeconds(210);
    private Duration extractBudget = Duration.ofSeconds(35);
    private Duration reviewBudget = Duration.ofSeconds(150);
    private Duration auditBudget = Duration.ofSeconds(20);
    private Duration finalizeBudget = Duration.ofSeconds(5);
    private Duration retrievalTimeout = Duration.ofSeconds(12);
    private Duration generationTimeout = Duration.ofSeconds(30);
    @Min(1) @Max(2) private int maxConcurrency = 2;
    @Min(1) @Max(12) private int maxQueries = 12;
    @Min(1) @Max(MAX_BODY_BYTES) private int maxBodyBytes = MAX_BODY_BYTES;
    @Min(1) @Max(MAX_TEXT_CODE_POINTS) private int maxTextCodePoints = MAX_TEXT_CODE_POINTS;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getTargetIndex() { return TARGET_INDEX; }
    public void setTargetIndex(String targetIndex) {
        if (!TARGET_INDEX.equals(targetIndex)) throw new IllegalArgumentException("fixed contract review index");
    }

    public Duration getTotalBudget() { return totalBudget; }
    public void setTotalBudget(Duration value) { totalBudget = value; }
    public Duration getExtractBudget() { return extractBudget; }
    public void setExtractBudget(Duration value) { extractBudget = value; }
    public Duration getReviewBudget() { return reviewBudget; }
    public void setReviewBudget(Duration value) { reviewBudget = value; }
    public Duration getAuditBudget() { return auditBudget; }
    public void setAuditBudget(Duration value) { auditBudget = value; }
    public Duration getFinalizeBudget() { return finalizeBudget; }
    public void setFinalizeBudget(Duration value) { finalizeBudget = value; }
    public Duration getRetrievalTimeout() { return retrievalTimeout; }
    public void setRetrievalTimeout(Duration value) { retrievalTimeout = value; }
    public Duration getGenerationTimeout() { return generationTimeout; }
    public void setGenerationTimeout(Duration value) { generationTimeout = value; }
    public int getMaxConcurrency() { return maxConcurrency; }
    public void setMaxConcurrency(int value) { maxConcurrency = value; }
    public int getMaxQueries() { return maxQueries; }
    public void setMaxQueries(int value) { maxQueries = value; }
    public int getMaxBodyBytes() { return maxBodyBytes; }
    public void setMaxBodyBytes(int value) { maxBodyBytes = value; }
    public int getMaxTextCodePoints() { return maxTextCodePoints; }
    public void setMaxTextCodePoints(int value) { maxTextCodePoints = value; }

    @AssertTrue(message = "positive stage budgets must fit the total and per-call limits must fit review")
    public boolean isBudgetValid() {
        return within(totalBudget, 210) && within(extractBudget, 35) && within(reviewBudget, 150)
                && within(auditBudget, 20) && within(finalizeBudget, 5)
                && within(retrievalTimeout, 12) && within(generationTimeout, 30)
                && extractBudget.plus(reviewBudget).plus(auditBudget).plus(finalizeBudget).compareTo(totalBudget) <= 0
                && retrievalTimeout.compareTo(reviewBudget) <= 0 && generationTimeout.compareTo(reviewBudget) <= 0;
    }

    private static boolean within(Duration duration, int maxSeconds) {
        return duration != null && duration.compareTo(Duration.ofMillis(1)) >= 0
                && duration.compareTo(Duration.ofSeconds(maxSeconds)) <= 0;
    }
}
