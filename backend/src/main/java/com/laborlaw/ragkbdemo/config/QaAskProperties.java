package com.laborlaw.ragkbdemo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@ConfigurationProperties(prefix = "rag.qa")
public class QaAskProperties {
    private int topK = 5;
    private double minScore = 0.55;
    private int maxQuoteChars = 1200;
    private int maxContextChars = 6000;
    private int sessionDays = 30;
    private int sequenceRetries = 3;
    private Duration staleAfter = Duration.ofMinutes(10);

    public int getTopK() { return topK; }
    public void setTopK(int topK) { if (topK < 1 || topK > 10) throw new IllegalArgumentException("topK must be between 1 and 10"); this.topK = topK; }
    public double getMinScore() { return minScore; }
    public void setMinScore(double minScore) { if (!Double.isFinite(minScore) || minScore < 0 || minScore > 1) throw new IllegalArgumentException("minScore must be between 0 and 1"); this.minScore = minScore; }
    public int getMaxQuoteChars() { return maxQuoteChars; }
    public void setMaxQuoteChars(int maxQuoteChars) { this.maxQuoteChars = positive(maxQuoteChars, "maxQuoteChars"); }
    public int getMaxContextChars() { return maxContextChars; }
    public void setMaxContextChars(int maxContextChars) { this.maxContextChars = positive(maxContextChars, "maxContextChars"); }
    public int getSessionDays() { return sessionDays; }
    public void setSessionDays(int sessionDays) { if (sessionDays < 1 || sessionDays > 90) throw new IllegalArgumentException("sessionDays must be between 1 and 90"); this.sessionDays = sessionDays; }
    public int getSequenceRetries() { return sequenceRetries; }
    public void setSequenceRetries(int sequenceRetries) { if (sequenceRetries < 1 || sequenceRetries > 5) throw new IllegalArgumentException("sequenceRetries must be between 1 and 5"); this.sequenceRetries = sequenceRetries; }
    public Duration getStaleAfter() { return staleAfter; }
    public void setStaleAfter(Duration staleAfter) { if (staleAfter == null || staleAfter.isZero() || staleAfter.isNegative()) throw new IllegalArgumentException("staleAfter must be positive"); this.staleAfter = staleAfter; }
    private int positive(int value, String name) { if (value <= 0) throw new IllegalArgumentException(name + " must be positive"); return value; }
}
