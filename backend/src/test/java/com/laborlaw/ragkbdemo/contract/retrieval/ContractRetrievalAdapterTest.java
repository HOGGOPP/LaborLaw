package com.laborlaw.ragkbdemo.contract.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties.TARGET_INDEX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractRetrievalAdapterTest {
    private final RagAiProperties ai = new RagAiProperties();
    private final ContractReviewProperties config = new ContractReviewProperties();
    private final AtomicInteger calls = new AtomicInteger();
    private final RagRetrievalRequest query = new RagRetrievalRequest("劳动合同法第17条，" + "法定条款".repeat(20),
            5, .55, "CN", LocalDate.of(2026, 12, 27));
    private final RequestBudget budget = RequestBudget.start(Duration.ofSeconds(8));
    private final EmbeddingGateway embedding = new EmbeddingGateway() {
        public int expectedDimension() { return expected; }
        public List<Double> embed(String question) { throw new AssertionError("budget required"); }
        public List<Double> embed(String question, RequestBudget supplied) {
            assertThat(supplied).isSameAs(budget);
            return Collections.nCopies(dimensions, 0.2);
        }
    };
    private int expected = 2048;
    private int dimensions = 2048;
    private volatile String path;
    private volatile String body;
    private HttpServer server;

    @AfterEach
    void closeServer() {
        if (server != null) server.stop(0);
    }

    private ContractRetrievalAdapter adapter() {
        return new ContractRetrievalAdapter(ai, config, embedding);
    }

    private void serve(int status, String json) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                path = exchange.getRequestURI().getPath();
                body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                var bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        ai.getElasticsearch().setUrl("http://127.0.0.1:" + server.getAddress().getPort());
        ai.getElasticsearch().setKnowledgeIndex(TARGET_INDEX);
        ai.getEmbedding().setDimension(2560);
    }

    private static String hit(int n) {
        return """
                {"_index":"legal_knowledge_index_v2","_score":0.9,"_source":{
                "document_status":"PUBLISHED","jurisdiction_code":"CN","source_title":"劳动合同法",
                "source_label":"标签","article_no":"第十七条","content":"条款%d","authority_level":1,
                "chunk_ref_id":%d,"document_version_id":%d,"effective_from":"2013-07-01"}}
                """.formatted(n, n, n);
    }

    private static String response(String knn, String lexical) {
        return """
                {"responses":[{"hits":{"hits":[%s]}},{"hits":{"hits":[%s]}}]}
                """.formatted(knn, lexical);
    }

    @Test
    void usesSnapshotForHybridPublishedQueriesAndFiltersBeforeReturningTopFive() throws Exception {
        serve(200, response(String.join(",", hit(1), hit(2).replace("PUBLISHED", "DRAFT"),
                hit(3).replace("CN", "US"), hit(4).replace("2013", "2099"), hit(5), hit(6)),
                String.join(",", hit(1), hit(7).replace("PUBLISHED", "DRAFT"), hit(8), hit(9), hit(10))));
        var retrieval = adapter();
        ai.getElasticsearch().setUrl("http://127.0.0.1:1");
        var result = retrieval.retrieve(query, budget);
        assertThat(ai.getEmbedding().getDimension()).isEqualTo(2560);
        assertThat(result.hits()).extracting(h -> h.chunkRefId()).containsExactly(1L, 8L, 9L, 5L, 10L);
        assertThat(path).isEqualTo("/" + TARGET_INDEX + "/_msearch");
        String[] lines = body.split("\n");
        assertThat(lines).hasSize(4);
        var mapper = new ObjectMapper();
        var vector = mapper.readTree(lines[1]);
        var keyword = mapper.readTree(lines[3]);
        assertThat(vector.at("/knn/query_vector").size()).isEqualTo(2048);
        assertThat(vector.at("/knn/filter/term/document_status").asText()).isEqualTo("PUBLISHED");
        assertThat(keyword.at("/query/bool/filter/0/term/document_status").asText()).isEqualTo("PUBLISHED");
        assertThat(keyword.at("/query/bool/must/bool/should").toString()).contains("第十七条", "30%");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "legal_knowledge_index_v1", "legal_knowledge_index_v2 ", "other_v2"})
    void wrongConfigurationIsRejectedBeforeEmbedding(String index) {
        ai.getElasticsearch().setKnowledgeIndex(index);
        assertMismatch(this::adapter);
    }

    @Test
    void runtimeDriftCannotSwitchToQaIndex() {
        ai.getElasticsearch().setKnowledgeIndex(TARGET_INDEX);
        var retrieval = adapter();
        ai.getElasticsearch().setKnowledgeIndex("legal_knowledge_index_v1");
        assertMismatch(() -> retrieval.retrieve(query, budget));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsMismatchedConcreteIndexEvenInTheOtherRanking(boolean vector) throws Exception {
        String wrong = hit(1).replace("index_v2", "index_v1");
        serve(200, response(vector ? wrong : hit(2), vector ? hit(2) : wrong));
        assertMismatch(() -> adapter().retrieve(query, budget));
        assertThat(calls.get()).isOne();
    }

    @Test
    void missingIndexIsNotAnEmptySuccessfulResult() throws Exception {
        serve(404, "{\"error\":{\"type\":\"index_not_found_exception\"}}");
        assertMismatch(() -> adapter().retrieve(query, budget));
        assertThat(calls.get()).isOne();
    }

    private void assertMismatch(Runnable work) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class, ex -> {
            assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.INDEX_MISMATCH);
            assertThat(ex.code().httpStatus().value()).isEqualTo(503);
        });
    }

    @Test
    void transientFailureDoesNotSpendAnUncountedSecondQuery() throws Exception {
        serve(503, "{}");
        assertThat(adapter().retrieve(query, budget).degraded()).isTrue();
        assertThat(calls.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-json", "{}", "{\"responses\":[]}"})
    void brokenResponseIsAQueryFailureRatherThanEvidenceOfAnotherIndex(String json) throws Exception {
        serve(200, json);
        var result = adapter().retrieve(query, budget);
        assertThat(result.degraded()).isTrue();
        assertThat(result.hits()).isEmpty();
        assertThat(calls.get()).isOne();
    }

    @Test
    void neitherMissingIndexMetadataNorAnEmptyRankingCanHideAnotherIndex() throws Exception {
        serve(200, response("", hit(2).replace("\"_index\":\"legal_knowledge_index_v2\",", "")));
        assertMismatch(() -> adapter().retrieve(query, budget));
    }

    @Test
    void gatewayStillRequires2048WhenProviderAcceptsLess() throws Exception {
        serve(200, response("", ""));
        expected = dimensions = 1024;
        assertThatThrownBy(() -> adapter().retrieve(query, budget)).isInstanceOfSatisfying(
                RagRetrievalException.class, ex -> assertThat(ex.getDiagnosticCode())
                        .isEqualTo("EMBEDDING_DIMENSION_MISMATCH"));
        assertThat(calls.get()).isZero();
    }

    @Test
    void invalidEmbeddingNeverReachesSearch() throws Exception {
        serve(200, response("", ""));
        dimensions = 2560;
        assertThatThrownBy(() -> adapter().retrieve(query, budget)).isInstanceOfSatisfying(
                RagRetrievalException.class, ex -> assertThat(ex.getDiagnosticCode())
                        .isEqualTo("EMBEDDING_DIMENSION_MISMATCH"));
        assertThat(calls.get()).isZero();
    }
}
