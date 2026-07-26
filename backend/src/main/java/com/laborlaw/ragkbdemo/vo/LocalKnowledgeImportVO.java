package com.laborlaw.ragkbdemo.vo;

public record LocalKnowledgeImportVO(
        String key,
        String file,
        String status,
        String jobKey,
        long documentId,
        long documentVersionId,
        int chunksTotal,
        int chunksIndexed
) {
}
