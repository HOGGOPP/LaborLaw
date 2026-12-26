package com.laborlaw.ragkbdemo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("rag.retrieval")
public class RetrievalProperties {
    public enum Mode { VECTOR_ONLY, HYBRID }
    private Mode mode = Mode.HYBRID;
    private int maxChunksPerVersion = 3;

    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = java.util.Objects.requireNonNull(mode); }

    public int getMaxChunksPerVersion() { return maxChunksPerVersion; }

    public void setMaxChunksPerVersion(int value) {
        if (value < 1) throw new IllegalArgumentException("maxChunksPerVersion must be positive");
        maxChunksPerVersion = value;
    }
}
