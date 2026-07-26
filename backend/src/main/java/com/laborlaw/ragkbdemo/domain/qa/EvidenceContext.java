package com.laborlaw.ragkbdemo.domain.qa;

import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable, request-scoped trusted evidence; rendered text is never reparsed. */
public final class EvidenceContext {

    private final List<Block> blocks;
    private final Map<Integer, RagRetrievalHit> hitsByCitation;
    private final String renderedText;

    public EvidenceContext(List<Block> blocks) {
        this.blocks = List.copyOf(blocks == null ? List.of() : blocks);
        Map<Integer, RagRetrievalHit> lookup = new LinkedHashMap<>();
        StringBuilder rendered = new StringBuilder();
        for (Block block : this.blocks) {
            if (lookup.putIfAbsent(block.citationNo(), block.hit()) != null) {
                throw new IllegalArgumentException("citationNo must be unique");
            }
            if (!rendered.isEmpty()) rendered.append("\n\n");
            rendered.append(block.renderedText());
        }
        this.hitsByCitation = Map.copyOf(lookup);
        this.renderedText = rendered.toString();
    }

    public List<Block> blocks() { return blocks; }

    public String renderedText() { return renderedText; }

    public RagRetrievalHit hitForCitation(int citationNo) {
        RagRetrievalHit hit = hitsByCitation.get(citationNo);
        if (hit == null) throw new IllegalArgumentException("citationNo is not in evidence context");
        return hit;
    }

    public record Block(int citationNo, RagRetrievalHit hit, String renderedText) {
        public Block {
            if (citationNo <= 0) throw new IllegalArgumentException("citationNo must be positive");
            if (hit == null) throw new IllegalArgumentException("hit must not be null");
            if (renderedText == null || renderedText.isBlank()) {
                throw new IllegalArgumentException("renderedText must not be blank");
            }
        }
    }
}
