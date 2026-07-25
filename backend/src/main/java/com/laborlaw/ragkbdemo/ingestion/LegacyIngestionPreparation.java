package com.laborlaw.ragkbdemo.ingestion;

import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbIngestionJob;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
import com.laborlaw.ragkbdemo.entity.LegalDocument;

import java.util.List;

public record LegacyIngestionPreparation(
        LegacyIngestionDisposition disposition,
        LegalDocument source,
        KnowledgeDocument document,
        KbDocumentVersion version,
        KbIngestionJob job,
        List<PreparedChunkRef> chunks,
        List<String> previousEsDocumentIds
) {
    public LegacyIngestionPreparation {
        chunks = List.copyOf(chunks);
        previousEsDocumentIds = List.copyOf(previousEsDocumentIds);
    }
}
