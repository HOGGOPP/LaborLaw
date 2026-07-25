package com.laborlaw.ragkbdemo.ingestion;

public record LegacyChunkDraft(
        int chunkNo,
        String sectionPath,
        String articleNo,
        String content,
        String contentSha256
) {
    public LegacyChunkDraft {
        if (chunkNo < 0) {
            throw new IllegalArgumentException("chunkNo must not be negative");
        }
        content = content == null ? "" : content.trim();
        if (content.isEmpty()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        if (contentSha256 == null
                || !contentSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "contentSha256 must be lowercase SHA-256");
        }
    }
}
