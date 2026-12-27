package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class LegalRetrievalServiceTest {
    private static final LocalDate AS_OF = LocalDate.of(2026, 7, 24);

    @Test
    void forwardsTheOriginalQuestionAndSameBudgetAndKeepsDefaultLimits() {
        var budget = RequestBudget.start(Duration.ofSeconds(30));
        String question = "没有签劳动合同，应如何维权？".repeat(8);
        var embedding = mock(EmbeddingGateway.class);
        when(embedding.embed(question, budget)).thenReturn(List.of(.1, .2));
        when(embedding.expectedDimension()).thenReturn(2);
        var candidates = mock(RetrievalCandidateGateway.class);
        var spec = new RetrievalCandidateGateway.SearchSpec(20, question, .55);
        when(candidates.search(List.of(.1, .2), spec, budget)).thenReturn(List.of(
                candidate(1, 1, .09, 1, "PUBLISHED", "CN", AS_OF, AS_OF, "a"),
                candidate(2, 1, .08, 1, "PUBLISHED", "CN", null, null, "b"),
                candidate(3, 1, .07, 1, "PUBLISHED", "CN", null, null, "c"),
                candidate(4, 1, .06, 1, "PUBLISHED", "CN", null, null, "d"),
                candidate(5, 2, .05, 1, "PUBLISHED", "CN", null, null, "e"),
                candidate(6, 2, .04, 1, "PUBLISHED", "CN", null, null, "f"),
                candidate(7, 2, .03, 1, "PUBLISHED", "CN", null, null, "g")));
        var service = new LegalRetrievalService(embedding, candidates);

        var result = service.retrieve(question, "CN", AS_OF, budget);

        assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId).containsExactly(1L, 2L, 3L, 5L, 6L);
        verify(embedding).embed(question, budget);
        verify(embedding, never()).embed(question);
        verify(candidates).search(List.of(.1, .2), spec, budget);
    }

    @Test
    void skipsEmbeddingAndSearchWhenLessThanAMillisecondRemains() {
        var embedding = mock(EmbeddingGateway.class);
        var candidates = mock(RetrievalCandidateGateway.class);
        var service = new LegalRetrievalService(embedding, candidates);
        var budget = RequestBudget.start(Duration.ofNanos(1));

        assertThatThrownBy(() -> service.retrieve(request(), budget))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_TIMEOUT"));
        verifyNoInteractions(embedding, candidates);
    }

    @Test
    void stopsAfterEmbeddingIfItUsedUpTheBudget() throws Exception {
        var nanos = new AtomicLong();
        var budget = budgetWithClock(Duration.ofSeconds(1), nanos::get);
        var embedding = mock(EmbeddingGateway.class);
        when(embedding.embed(anyString(), same(budget))).thenAnswer(call -> {
            nanos.set(Duration.ofSeconds(1).toNanos());
            return List.of(.1, .2);
        });
        when(embedding.expectedDimension()).thenReturn(2);
        var candidates = mock(RetrievalCandidateGateway.class);
        var service = new LegalRetrievalService(embedding, candidates);

        assertThatThrownBy(() -> service.retrieve(request(), budget))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_TIMEOUT"));
        verify(embedding).embed(request().question(), budget);
        verifyNoInteractions(candidates);
    }

    @Test
    void legacyRetrieveWithoutBudgetCallsSingleArgEmbed() {
        var req = request();
        var embedding = mock(EmbeddingGateway.class);
        when(embedding.embed(req.question())).thenReturn(List.of(.1, .2));
        when(embedding.expectedDimension()).thenReturn(2);
        var candidates = mock(RetrievalCandidateGateway.class);
        when(candidates.search(eq(List.of(.1, .2)), any())).thenReturn(List.of());
        var service = new LegalRetrievalService(embedding, candidates);

        assertThat(service.retrieve(req).hits()).isEmpty();
        verify(embedding).embed(req.question());
        verify(embedding, never()).embed(anyString(), any());
        verify(candidates).search(eq(List.of(.1, .2)), any());
    }

    static RequestBudget budgetWithClock(Duration total, LongSupplier nanos) throws NoSuchMethodException {
        return BeanUtils.instantiateClass(RequestBudget.class.getDeclaredConstructor(
                Duration.class, LongSupplier.class), total, nanos);
    }

    @Test
    void neverRetriesAnOutageAtTheServiceLayer() {
        var budget = RequestBudget.start(Duration.ofSeconds(30));
        var candidates = mock(RetrievalCandidateGateway.class);
        when(candidates.search(anyList(), any(), same(budget)))
                .thenThrow(new RagRetrievalException("SEARCH_UNAVAILABLE", "outage"));
        var service = new LegalRetrievalService(embedding(List.of(.1, .2), 2), candidates);

        assertThat(service.retrieve(request(), budget).diagnosticCode()).isEqualTo("SEARCH_UNAVAILABLE");
        verify(candidates).search(anyList(), any(), same(budget));
        verifyNoMoreInteractions(candidates);
    }

    @Test
    void legacyLambdaAlsoChecksBudgetBeforeSearch() {
        RetrievalCandidateGateway gateway = (vector, spec) -> {
            throw new AssertionError("legacy search must not run");
        };
        assertThatThrownBy(() -> gateway.search(List.of(.1, .2),
                new RetrievalCandidateGateway.SearchSpec(20, null, .55), RequestBudget.start(Duration.ofNanos(1))))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_TIMEOUT"));
    }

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
                .containsExactly(3L, 2L);
    }

    @Test
    void acceptsCustomCapAndBreaksScoreTiesByAuthority() {
        RetrievalProperties config = new RetrievalProperties();
        assertThatThrownBy(() -> config.setMaxChunksPerVersion(0))
                .isInstanceOf(IllegalArgumentException.class);
        config.setMaxChunksPerVersion(1);
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2), (vector, limit) -> List.of(
                candidate(1, 5, .9, 5, "PUBLISHED", "CN", null, null, "first"),
                candidate(2, 5, .9, 1, "PUBLISHED", "CN", null, null, "second")), config);
        assertThat(service.retrieve(request()).hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(2L);
    }

    @Test
    void reciprocalRanksAccumulateOncePerRouteAndOrderSharedHitFirst() {
        var a = candidate(1, 5, .95, 1, "PUBLISHED", "CN", null, null, "a");
        var b = candidate(2, 5, .67, 5, "PUBLISHED", "CN", null, null, "b");
        var c = candidate(3, 6, 99, 1, "PUBLISHED", "CN", null, null, "c");
        var result = ReciprocalRankFusion.fuse(List.of(a, a, b), List.of(c, b));
        assertThat(result).extracting(RetrievalCandidate::chunkRefId).containsExactly(2L, 1L, 3L);
        assertThat(result).extracting(RetrievalCandidate::score)
                .containsExactly(2.0 / 62, 1.0 / 61, 1.0 / 61);
    }

    @Test
    void vectorOnlyPassesNoKeywordsAndHonorsMinScore() {
        var config = new RetrievalProperties();
        config.setMode(RetrievalProperties.Mode.VECTOR_ONLY);
        var service = new LegalRetrievalService(embedding(List.of(.1,.2), 2), (v, spec) -> {
            assertThat(spec.hybrid()).isFalse();
            assertThat(spec.limit()).isEqualTo(20);
            return List.of(candidate(1, 5, .59, 1, "PUBLISHED", "CN", null, null, "a"));
        }, config);
        assertThat(service.retrieve(request()).hits()).isEmpty();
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
    void keepsDifferentClausesOfOneVersion() {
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
                .containsExactly(1L, 2L);
    }

    @Test
    void ranksByScoreAndCountsOnlyUniqueChunksTowardsDefaultVersionCap() {
        LegalRetrievalService service = new LegalRetrievalService(
                embedding(List.of(0.1, 0.2), 2), (vector, limit) -> List.of(
                candidate(1, 1, .65, 1, "PUBLISHED", "CN", null, null, "other"),
                candidate(314, 5, .96, 5, "PUBLISHED", "CN", null, null, "第十七条"),
                candidate(314, 5, .95, 5, "PUBLISHED", "CN", null, null, "duplicate id"),
                candidate(315, 5, .94, 5, "PUBLISHED", "CN", null, null, "第十八条"),
                candidate(316, 5, .93, 5, "PUBLISHED", "CN", null, null, "第十九条"),
                candidate(317, 5, .92, 5, "PUBLISHED", "CN", null, null, "第二十条")));
        assertThat(service.retrieve(request()).hits()).extracting(RagRetrievalHit::chunkRefId)
                .containsExactly(314L, 315L, 316L, 1L);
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
