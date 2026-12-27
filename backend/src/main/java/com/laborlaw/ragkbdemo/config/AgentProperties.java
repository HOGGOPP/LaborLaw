package com.laborlaw.ragkbdemo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Server limits shared by all branches of one ask, including any fallback. */
@Component
@ConfigurationProperties(prefix = "rag.agent")
public class AgentProperties {
    private boolean enabled;
    private boolean toolsEnabled = true;
    private Duration totalBudget = Duration.ofSeconds(220);
    private int maxRetrievalSteps = 3;
    private int maxConcurrency = 2;
    private boolean bm25LongQueryEnabled;
    private int bm25LongQueryThreshold = 80;
    private int bm25LongQueryMinMatchPercent = 30;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public boolean isToolsEnabled() { return toolsEnabled; }
    public void setToolsEnabled(boolean toolsEnabled) { this.toolsEnabled = toolsEnabled; }

    public Duration getTotalBudget() { return totalBudget; }
    public void setTotalBudget(Duration totalBudget) {
        if (totalBudget == null || totalBudget.isZero() || totalBudget.isNegative()
                || totalBudget.compareTo(Duration.ofSeconds(240)) >= 0) {
            throw new IllegalArgumentException("totalBudget must be positive and below the 240s client timeout");
        }
        this.totalBudget = totalBudget;
    }

    public int getMaxRetrievalSteps() { return maxRetrievalSteps; }
    public void setMaxRetrievalSteps(int value) {
        maxRetrievalSteps = bounded(value, 3, "maxRetrievalSteps");
    }

    public int getMaxConcurrency() { return maxConcurrency; }
    public void setMaxConcurrency(int value) {
        maxConcurrency = bounded(value, 2, "maxConcurrency");
    }

    public boolean isBm25LongQueryEnabled() { return bm25LongQueryEnabled; }
    public void setBm25LongQueryEnabled(boolean value) { bm25LongQueryEnabled = value; }

    public int getBm25LongQueryThreshold() { return bm25LongQueryThreshold; }
    public void setBm25LongQueryThreshold(int value) {
        bm25LongQueryThreshold = bounded(value, 2000, "bm25LongQueryThreshold");
    }

    public int getBm25LongQueryMinMatchPercent() { return bm25LongQueryMinMatchPercent; }
    public void setBm25LongQueryMinMatchPercent(int value) {
        bm25LongQueryMinMatchPercent = bounded(value, 100, "bm25LongQueryMinMatchPercent");
    }

    private static int bounded(int value, int max, String name) {
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(name + " must be between 1 and " + max);
        }
        return value;
    }
}
