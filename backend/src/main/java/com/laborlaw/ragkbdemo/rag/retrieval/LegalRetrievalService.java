package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.laborlaw.ragkbdemo.rag.retrieval.RetrievalCandidateGateway.checkBudget;

@Service
public class LegalRetrievalService {
    private static final Logger LOG = LoggerFactory.getLogger(LegalRetrievalService.class);
    private static final int CANDIDATE_MULTIPLIER = 4;
    private static final int MAX_CANDIDATES = 40;
    private static final Set<String> DEGRADED_CODES = Set.of(
            "EMBEDDING_UNAVAILABLE", "SEARCH_UNAVAILABLE");

    private final EmbeddingGateway embeddingGateway;
    private final RetrievalCandidateGateway candidateGateway;
    private final RetrievalProperties properties;
    private final QaAskProperties qa;

    LegalRetrievalService(EmbeddingGateway embedding, RetrievalCandidateGateway candidates) {
        this(embedding, candidates, new RetrievalProperties());
    }

    public LegalRetrievalService(
            EmbeddingGateway embeddingGateway,
            RetrievalCandidateGateway candidateGateway,
            RetrievalProperties properties
    ) {
        this(embeddingGateway, candidateGateway, properties, new QaAskProperties());
    }

    @Autowired
    public LegalRetrievalService(
            EmbeddingGateway embeddingGateway,
            RetrievalCandidateGateway candidateGateway,
            RetrievalProperties properties,
            QaAskProperties qa
    ) {
        this.properties = properties;
        this.qa = qa;
        this.embeddingGateway = embeddingGateway;
        this.candidateGateway = candidateGateway;
    }

    public RagRetrievalResult retrieve(String question, String jurisdictionCode, LocalDate asOfDate,
                                       RequestBudget budget) {
        return retrieve(new RagRetrievalRequest(question, qa.getTopK(), qa.getMinScore(),
                jurisdictionCode, asOfDate), budget);
    }

    public RagRetrievalResult retrieve(RagRetrievalRequest request) {
        return retrieve(request, null);
    }

    public RagRetrievalResult retrieve(RagRetrievalRequest request, RequestBudget budget) {
        checkBudget(budget);
        List<Double> vector;
        try {
            vector = budget == null ? embeddingGateway.embed(request.question())
                    : embeddingGateway.embed(request.question(), budget);
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex, budget);
        }
        checkBudget(budget);
        int expected = embeddingGateway.expectedDimension();
        if (!EmbeddingVectorValidator.hasExpectedDimension(vector, expected)) {
            throw new RagRetrievalException(
                    "EMBEDDING_DIMENSION_MISMATCH",
                    "embedding dimension does not match configured index dimension");
        }
        if (!EmbeddingVectorValidator.hasOnlyFiniteValues(vector)) {
            throw new RagRetrievalException(
                    "EMBEDDING_INVALID_VALUE",
                    "embedding contains a non-finite value");
        }
        vector = List.copyOf(vector);

        boolean hybrid = properties.getMode() == RetrievalProperties.Mode.HYBRID;
        List<RetrievalCandidate> candidates;
        try {
            int candidateLimit = Math.min(
                    MAX_CANDIDATES, request.topK() * CANDIDATE_MULTIPLIER);
            var spec = new RetrievalCandidateGateway.SearchSpec(
                    candidateLimit, hybrid ? request.question() : null, request.minScore());
            candidates = budget == null ? candidateGateway.search(vector, spec)
                    : candidateGateway.search(vector, spec, budget);
        } catch (RagRetrievalException ex) {
            return degradeOrRethrow(ex, budget);
        }

        Map<Long, Integer> counts = new HashMap<>();
        Set<Long> chunkIds = new HashSet<>();
        Set<String> normalizedQuotes = new HashSet<>();
        List<RetrievalCandidate> accepted = new ArrayList<>();
        candidates.stream()
                // Hybrid scores are reciprocal ranks. Apply the vector threshold before fusion.
                .filter(candidate -> hybrid || candidate.score() >= request.minScore())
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
                    Long version = candidate.documentVersionId();
                    if (counts.getOrDefault(version, 0) < properties.getMaxChunksPerVersion()
                            && !chunkIds.contains(candidate.chunkRefId())
                            && !normalizedQuotes.contains(normalizedQuote)) {
                        counts.merge(version, 1, Integer::sum);
                        chunkIds.add(candidate.chunkRefId());
                        normalizedQuotes.add(normalizedQuote);
                        accepted.add(candidate);
                    }
                });

        List<RagRetrievalHit> hits = accepted.stream()
                .limit(request.topK())
                .map(this::toHit)
                .toList();
        checkBudget(budget);
        LOG.info("retrieval mode={} chunkIds={}", properties.getMode().name().toLowerCase(Locale.ROOT),
                hits.stream().map(RagRetrievalHit::chunkRefId).toList());
        return RagRetrievalResult.success(hits);
    }

    private RagRetrievalResult degradeOrRethrow(RagRetrievalException ex, RequestBudget budget) {
        checkBudget(budget);
        if (DEGRADED_CODES.contains(ex.getDiagnosticCode())) {
            return RagRetrievalResult.degraded(ex.getDiagnosticCode());
        }
        throw ex;
    }

    private Comparator<RetrievalCandidate> candidateOrder() {
        return Comparator
                .comparingDouble(RetrievalCandidate::score).reversed()
                .thenComparing(
                        RetrievalCandidate::authorityLevel,
                        Comparator.nullsLast(Integer::compareTo))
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
