package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class EvidenceContextFactory {
    private final QaAskProperties properties;

    public EvidenceContextFactory(QaAskProperties properties) {
        if (properties == null) throw new IllegalArgumentException("properties must not be null");
        this.properties = properties;
    }

    public EvidenceContext create(List<RagRetrievalHit> hits) {
        List<EvidenceContext.Block> blocks = new ArrayList<>();
        int length = 0;
        int citationNo = 1;
        for (RagRetrievalHit hit : hits == null ? List.<RagRetrievalHit>of() : hits) {
            validateIds(hit);
            String rendered = render(citationNo, hit);
            int separator = blocks.isEmpty() ? 0 : 2;
            if (length + separator + codePoints(rendered) > properties.getMaxContextChars()) break;
            blocks.add(new EvidenceContext.Block(citationNo++, hit, rendered));
            length += separator + codePoints(rendered);
        }
        return new EvidenceContext(blocks);
    }

    private void validateIds(RagRetrievalHit hit) {
        if (hit == null || hit.chunkRefId() == null || hit.chunkRefId() <= 0) {
            throw new IllegalArgumentException("chunkRefId must be positive");
        }
        if (hit.documentVersionId() == null || hit.documentVersionId() <= 0) {
            throw new IllegalArgumentException("documentVersionId must be positive");
        }
    }

    private String render(int citationNo, RagRetrievalHit hit) {
        return "[" + citationNo + "]\n"
                + "chunkRefId=" + hit.chunkRefId() + "\n"
                + "documentVersionId=" + hit.documentVersionId() + "\n"
                + "sourceTitle=" + text(hit.sourceTitle()) + "\n"
                + "section=" + text(hit.section()) + "\n"
                + "articleNo=" + text(hit.articleNo()) + "\n"
                + "content=" + quote(hit.quote());
    }

    private String quote(String quote) {
        String safeQuote = text(quote);
        if (codePoints(safeQuote) <= properties.getMaxQuoteChars()) return safeQuote;
        return safeQuote.substring(0, safeQuote.offsetByCodePoints(0, properties.getMaxQuoteChars()));
    }

    private int codePoints(String value) { return value.codePointCount(0, value.length()); }

    private String text(String value) { return value == null ? "" : value; }
}
