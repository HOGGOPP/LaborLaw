package com.laborlaw.ragkbdemo.rag.retrieval;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegalRetrievalServiceTest {
    private static final LocalDate AS_OF = LocalDate.of(2026, 7, 24);

    @Test
    void filtersDeduplicatesSortsAndTruncates() {
        EmbeddingGateway embedding = embedding(List.of(0.1, 0.2), 2);
        RetrievalCandidateGateway candidates = (vector, limit) -> List.of(
                candidate(3L, 30L, 0.95, 3, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "相同 引用正文"),
                candidate(2L, 20L, 0.80, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "更权威正文"),
                candidate(4L, 30L, 0.94, 3, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "相同引用正文"),
                candidate(5L, 50L, 0.99, 1, "DRAFT", "CN",
                        AS_OF.minusYears(1), null, "未发布"),
                candidate(6L, 60L, 0.99, 1, "PUBLISHED", "US",
                        AS_OF.minusYears(1), null, "错误辖区"),
                candidate(7L, 70L, 0.99, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(2), AS_OF.minusDays(1), "已失效"),
                candidate(8L, 80L, 0.40, 1, "PUBLISHED", "CN",
                        AS_OF.minusYears(1), null, "低分")
        );
        LegalRetrievalService service = new LegalRetrievalService(embedding, candidates);

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("工资问题", 2, 0.6, "CN", AS_OF));

        assertThat(result.degraded()).isFalse();
        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(2L, 3L);
    }

    @Test
    void returnsEmptySuccessWhenThereAreNoCandidates() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2), (vector, limit) -> List.of());

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF));

        assertThat(result.hits()).isEmpty();
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void rejectsEmbeddingDimensionMismatch() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1), 2), (vector, limit) -> List.of());

        assertThatThrownBy(() -> service.retrieve(
                new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF)))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
    }

    @Test
    void rejectsNonFiniteEmbeddingBeforeCandidateSearch() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, Double.POSITIVE_INFINITY), 2),
                (vector, limit) -> {
                    throw new AssertionError("candidate search must not run");
                });

        assertThatThrownBy(() -> service.retrieve(request()))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_INVALID_VALUE");
    }

    @Test
    void returnsDifferentDegradedCodesForEmbeddingAndSearchOutages() {
        EmbeddingGateway failedEmbedding = new EmbeddingGateway() {
            @Override
            public List<Double> embed(String question) {
                throw new RagRetrievalException(
                        "EMBEDDING_UNAVAILABLE", "embedding unavailable");
            }

            @Override
            public int expectedDimension() {
                return 2;
            }
        };
        LegalRetrievalService embeddingService =
                new LegalRetrievalService(failedEmbedding, (vector, limit) -> List.of());
        assertThat(embeddingService.retrieve(request()).diagnosticCode())
                .isEqualTo("EMBEDDING_UNAVAILABLE");

        LegalRetrievalService searchService = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2),
                (vector, limit) -> {
                    throw new RagRetrievalException(
                            "SEARCH_UNAVAILABLE", "search unavailable");
                });
        assertThat(searchService.retrieve(request()).diagnosticCode())
                .isEqualTo("SEARCH_UNAVAILABLE");
    }

    @Test
    void rejectsDifferentQuoteFromAnAlreadyAcceptedVersion() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2),
                (vector, limit) -> List.of(
                        candidate(1L, 10L, 0.90, 1, "PUBLISHED", "CN",
                                AS_OF.minusYears(1), null, "first quote"),
                        candidate(2L, 10L, 0.80, 1, "PUBLISHED", "CN",
                                AS_OF.minusYears(1), null, "second quote")));

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("wage question", 5, 0.6, "CN", AS_OF));

        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(1L);
    }

    @Test
    void duplicateQuoteDoesNotReserveRejectedCandidatesVersion() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2),
                (vector, limit) -> List.of(
                        candidate(1L, 10L, 0.90, 1, "PUBLISHED", "CN",
                                AS_OF.minusYears(1), null, "same quote"),
                        candidate(2L, 20L, 0.80, 1, "PUBLISHED", "CN",
                                AS_OF.minusYears(1), null, "same, quote!"),
                        candidate(3L, 20L, 0.70, 1, "PUBLISHED", "CN",
                                AS_OF.minusYears(1), null, "unique quote")));

        RagRetrievalResult result = service.retrieve(
                new RagRetrievalRequest("wage question", 5, 0.6, "CN", AS_OF));

        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(1L, 3L);
    }

    private RagRetrievalRequest request() {
        return new RagRetrievalRequest("工资问题", 5, 0.6, "CN", AS_OF);
    }

    private EmbeddingGateway embedding(List<Double> vector, int dimension) {
        return new EmbeddingGateway() {
            @Override
            public List<Double> embed(String question) {
                return vector;
            }

            @Override
            public int expectedDimension() {
                return dimension;
            }
        };
    }

    private RetrievalCandidate candidate(
            long chunkId,
            long versionId,
            double score,
            int authority,
            String status,
            String jurisdiction,
            LocalDate from,
            LocalDate to,
            String quote
    ) {
        return new RetrievalCandidate(
                chunkId, versionId, score, "来源" + versionId, "LAW", "章节",
                "第一条", "https://example.test/" + versionId, quote, authority,
                from, to, status, jurisdiction);
    }
}
