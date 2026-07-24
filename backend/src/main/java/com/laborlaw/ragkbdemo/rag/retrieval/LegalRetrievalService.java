package com.laborlaw.ragkbdemo.rag.retrieval;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class LegalRetrievalService {
    private static final int CANDIDATE_MULTIPLIER = 4;
    private static final int MAX_CANDIDATES = 40;
    private static final Set<String> DEGRADED_CODES = Set.of(
            "EMBEDDING_UNAVAILABLE", "SEARCH_UNAVAILABLE");

    private final EmbeddingGateway embeddingGateway;
    private final RetrievalCandidateGateway candidateGateway;

    public LegalRetrievalService(
            EmbeddingGateway embeddingGateway,
            RetrievalCandidateGateway candidateGateway
    ) {
        this.embeddingGateway = embeddingGateway;
        this.candidateGateway = candidateGateway;
    }

    public RagRetrievalResult retrieve(RagRetrievalRequest request) {
        List<Double> vector;
        try {
            vector = List.copyOf(embeddingGateway.embed(request.question()));
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex);
        }
        int expected = embeddingGateway.expectedDimension();
        if (vector.size() != expected) {
            throw new RagRetrievalException(
                    "EMBEDDING_DIMENSION_MISMATCH",
                    "embedding dimension does not match configured index dimension");
        }

        List<RetrievalCandidate> candidates;
        try {
            int candidateLimit = Math.min(
                    MAX_CANDIDATES, request.topK() * CANDIDATE_MULTIPLIER);
            candidates = candidateGateway.search(vector, candidateLimit);
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex);
        }

        Set<Long> versions = new HashSet<>();
        Set<String> normalizedQuotes = new HashSet<>();
        List<RetrievalCandidate> accepted = new ArrayList<>();
        candidates.stream()
                .filter(candidate -> candidate.score() >= request.minScore())
                .filter(candidate -> "PUBLISHED".equalsIgnoreCase(
                        candidate.documentStatus()))
                .filter(candidate -> request.jurisdictionCode().equalsIgnoreCase(
                        candidate.jurisdictionCode()))
                .filter(candidate -> candidate.effectiveFrom() == null
                        || !candidate.effectiveFrom().isAfter(request.asOfDate()))
                .filter(candidate -> candidate.effectiveTo() == null
                        || !candidate.effectiveTo().isBefore(request.asOfDate()))
                .sorted(candidateOrder())
                .forEach(candidate -> {
                    String normalizedQuote = normalizeQuote(candidate.quote());
                    if (!versions.contains(candidate.documentVersionId())
                            && !normalizedQuotes.contains(normalizedQuote)) {
                        versions.add(candidate.documentVersionId());
                        normalizedQuotes.add(normalizedQuote);
                        accepted.add(candidate);
                    }
                });

        List<RagRetrievalHit> hits = accepted.stream()
                .limit(request.topK())
                .map(this::toHit)
                .toList();
        return RagRetrievalResult.success(hits);
    }

    private RagRetrievalResult degradeOrRethrow(RagRetrievalException ex) {
        if (DEGRADED_CODES.contains(ex.getDiagnosticCode())) {
            return RagRetrievalResult.degraded(ex.getDiagnosticCode());
        }
        throw ex;
    }

    private Comparator<RetrievalCandidate> candidateOrder() {
        return Comparator
                .comparing(
                        RetrievalCandidate::authorityLevel,
                        Comparator.nullsLast(Integer::compareTo))
                .thenComparing(
                        RetrievalCandidate::score,
                        Comparator.reverseOrder())
                .thenComparing(
                        RetrievalCandidate::chunkRefId,
                        Comparator.nullsLast(Long::compareTo));
    }

    private String normalizeQuote(String quote) {
        String value = quote == null ? "" : quote;
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private RagRetrievalHit toHit(RetrievalCandidate candidate) {
        return new RagRetrievalHit(
                candidate.chunkRefId(),
                candidate.documentVersionId(),
                candidate.score(),
                candidate.sourceTitle(),
                candidate.sourceLabel(),
                candidate.section(),
                candidate.articleNo(),
                candidate.sourceUrl(),
                candidate.quote(),
                candidate.authorityLevel(),
                candidate.effectiveFrom(),
                candidate.effectiveTo());
    }
}
