package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Request-local selection, before the coordinator freezes public citation numbers. */
public final class EvidenceMerger {
    private static final Pattern PUNCTUATION = Pattern.compile("[\\p{P}\\p{S}\\p{Z}\\s]+");
    private static final Comparator<RagRetrievalHit> RANK = Comparator
            .comparingDouble(RagRetrievalHit::score).reversed()
            .thenComparing(RagRetrievalHit::authorityLevel, Comparator.nullsLast(Integer::compareTo))
            .thenComparing(RagRetrievalHit::chunkRefId)
            .thenComparing(RagRetrievalHit::documentVersionId);

    private final QaAskProperties qa;
    private final RetrievalProperties retrieval;

    public EvidenceMerger(QaAskProperties qa, RetrievalProperties retrieval) {
        this.qa = Objects.requireNonNull(qa);
        this.retrieval = Objects.requireNonNull(retrieval);
    }

    public record Merged(List<RagRetrievalHit> hits, Map<String, List<RagRetrievalHit>> coverage) {
        public Merged {
            hits = List.copyOf(hits);
            coverage = Map.copyOf(coverage);
        }
    }

    public Merged merge(AgentPlan plan, Map<String, List<RagRetrievalHit>> byItem) {
        Map<Chunk, Group> chunks = new HashMap<>();
        Map<String, Group> quotes = new HashMap<>();
        List<Candidate> ranked = new ArrayList<>();
        Map<String, List<RagRetrievalHit>> coverage = new LinkedHashMap<>();
        for (AgentPlan.Item item : plan.items()) {
            coverage.put(item.itemId(), new ArrayList<>());
            for (RagRetrievalHit hit : byItem.getOrDefault(item.itemId(), List.of())) {
                if (hit.chunkRefId() == null || hit.chunkRefId() < 1 || hit.documentVersionId() == null
                        || hit.documentVersionId() < 1 || !Double.isFinite(hit.score())) {
                    throw new IllegalArgumentException("invalid evidence hit");
                }
                if (hit.quote() == null || hit.quote().isBlank()) continue;
                String quote = PUNCTUATION.matcher(Normalizer.normalize(hit.quote(), Normalizer.Form.NFKC)
                        .toLowerCase(Locale.ROOT)).replaceAll("");
                if (quote.isEmpty()) continue;
                Chunk chunk = new Chunk(hit.chunkRefId(), hit.documentVersionId());
                Group group = chunks.computeIfAbsent(chunk, key -> new Group());
                Group sameQuote = quotes.putIfAbsent(quote, group);
                if (sameQuote != null) group.join(sameQuote);
                group.root().items.add(item.itemId());
                ranked.add(new Candidate(hit, group));
            }
        }
        ranked.sort(Comparator.comparing(Candidate::hit, RANK));
        Selection selection = new Selection(coverage);
        // One pass in plan order. A shared hit may already have served a later item.
        for (String id : coverage.keySet()) {
            if (!coverage.get(id).isEmpty()) continue;
            for (Candidate candidate : ranked) {
                if (candidate.group.root().items.contains(id) && selection.take(candidate)) break;
            }
        }
        for (Candidate candidate : ranked) {
            if (selection.hits.size() == qa.getTopK()) break;
            selection.take(candidate);
        }
        coverage.replaceAll((id, hits) -> List.copyOf(hits));
        return new Merged(selection.hits, coverage);
    }

    private record Chunk(long chunkRefId, long documentVersionId) { }
    private record Candidate(RagRetrievalHit hit, Group group) { }

    // A later hit can link two previously separate groups by ID and by quote.
    private static final class Group {
        private final Set<String> items = new HashSet<>();
        private Group parent = this;

        Group root() {
            if (parent != this) parent = parent.root();
            return parent;
        }

        void join(Group other) {
            Group left = root();
            Group right = other.root();
            if (left != right) {
                left.items.addAll(right.items);
                right.parent = left;
            }
        }
    }

    private final class Selection {
        private final List<RagRetrievalHit> hits = new ArrayList<>();
        private final Set<Group> chosen = new HashSet<>();
        private final Map<Long, Integer> counts = new HashMap<>();
        private final Map<String, List<RagRetrievalHit>> coverage;
        private long used;

        Selection(Map<String, List<RagRetrievalHit>> coverage) {
            this.coverage = coverage;
        }

        boolean take(Candidate candidate) {
            RagRetrievalHit hit = candidate.hit;
            Group group = candidate.group.root();
            if (chosen.contains(group) || hits.size() >= qa.getTopK()
                    || counts.getOrDefault(hit.documentVersionId(), 0) >= retrieval.getMaxChunksPerVersion()) {
                return false;
            }
            long cost = blockLength(hit, hits.size() + 1) + (hits.isEmpty() ? 0 : 2);
            if (used + cost > qa.getMaxContextChars()) return false;
            used += cost;
            chosen.add(group);
            counts.merge(hit.documentVersionId(), 1, Integer::sum);
            hits.add(hit);
            for (String id : group.items) coverage.get(id).add(hit);
            return true;
        }
    }

    // Keep the same code point cost as EvidenceContextFactory, including header and quote truncation.
    private long blockLength(RagRetrievalHit hit, int position) {
        String header = "[" + position + "]\nchunkRefId=" + hit.chunkRefId()
                + "\ndocumentVersionId=" + hit.documentVersionId()
                + "\nsourceTitle=" + Objects.toString(hit.sourceTitle(), "")
                + "\nsection=" + Objects.toString(hit.section(), "")
                + "\narticleNo=" + Objects.toString(hit.articleNo(), "") + "\ncontent=";
        return (long) header.codePointCount(0, header.length())
                + Math.min(qa.getMaxQuoteChars(), hit.quote().codePointCount(0, hit.quote().length()));
    }
}
