package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.laborlaw.ragkbdemo.rag.retrieval.LegalRetrievalServiceTest.budgetWithClock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ElasticsearchRetrievalCandidateGatewayTest {
    private static final String SUCCESS_RESPONSE = """
            {
              "hits": {
                "hits": [
                  {
                    "_score": 0.91,
                    "_source": {
                      "chunk_ref_id": 11,
                      "document_version_id": 22,
                      "document_status": "PUBLISHED",
                      "jurisdiction_code": "CN",
                      "source_title": "劳动合同法",
                      "source_label": "LAW",
                      "section": "第一章",
                      "article_no": "第一条",
                      "source_url": "https://example.test/law",
                      "content": "引用正文",
                      "authority_level": 1,
                      "effective_from": "2020-01-01",
                      "effective_to": null
                    }
                  }
                ]
              }
            }
            """;

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private static final List<Double> VECTOR = List.of(.1, .2);
    private static final RetrievalCandidateGateway.SearchSpec VECTOR_ONLY =
            new RetrievalCandidateGateway.SearchSpec(20, null, .55);

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void skipsHttpEntirelyIfBudgetIsBelowOneMillisecond() throws Exception {
        var gateway = gateway(200, SUCCESS_RESPONSE, new AtomicReference<>(), new AtomicReference<>());
        var budget = budgetWithClock(Duration.ofNanos(999_999), () -> 0L);
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, budget))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_TIMEOUT"));
        assertThat(requests.get()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 502, 503, 504})
    void retriesExplicitlyTransientHttpStatusOnlyOnce(int status) throws Exception {
        var gateway = gateway(status, "", new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, RequestBudget.start(Duration.ofSeconds(20))))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_UNAVAILABLE"));
        assertThat(requests.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 500, 501})
    void neverRetriesPermanentOrUnclassifiedHttpErrors(int status) throws Exception {
        var gateway = gateway(status, "", new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, RequestBudget.start(Duration.ofSeconds(20))))
                .isInstanceOf(RagRetrievalException.class);
        assertThat(requests.get()).isOne();
    }

    @Test
    void neverRetriesMappingErrorsEvenBehindAGatewayError() throws Exception {
        var gateway = gateway(503, """
                {"error":{"type":"search_phase_execution_exception",
                "root_cause":[{"type":"mapper_parsing_exception","reason":"private"}]}}
                """, new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, RequestBudget.start(Duration.ofSeconds(20))))
                .isInstanceOf(RagRetrievalException.class).hasMessageNotContaining("private");
        assertThat(requests.get()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"status\":400,\"error\":{\"type\":\"mapper_parsing_exception\"}}",
            "{\"_shards\":{\"failed\":1},\"hits\":{\"hits\":[]}}",
            "{\"timed_out\":true,\"hits\":{\"hits\":[]}}"
    })
    void partialResultsAreRejectedEvenIfNoVectorsQualify(String failure) throws Exception {
        String body = "{\"responses\":[{\"hits\":{\"hits\":[]}}," + failure + "]}";
        var gateway = gateway(200, body, new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(VECTOR, new RetrievalCandidateGateway.SearchSpec(20, "问题", .55),
                RequestBudget.start(Duration.ofSeconds(20)))).isInstanceOf(RagRetrievalException.class);
        assertThat(requests.get()).isOne();
    }

    @Test
    void doesNotSpendLastMillisecondsOnAnotherAttempt() throws Exception {
        var gateway = gateway(429, "", new AtomicReference<>(), new AtomicReference<>());
        var budget = budgetWithClock(Duration.ofSeconds(1), () -> requests.get() == 0 ? 0L : 999_000_000L);
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, budget))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_UNAVAILABLE"));
        assertThat(requests.get()).isOne();
    }

    @Test
    void retryRecomputesRemainingTimeAndCanRecoverFromATransportTimeout() throws Exception {
        var client = mock(HttpClient.class);
        var gateway = gateway(client);
        var nanos = new AtomicLong();
        var budget = budgetWithClock(Duration.ofSeconds(20), nanos::get);
        when(client.<String>sendAsync(any(), any())).thenAnswer(call -> {
            nanos.set(Duration.ofMillis(18_500).toNanos());
            return CompletableFuture.failedFuture(new HttpTimeoutException("timeout"));
        }).thenAnswer(call -> completedResponse(200, SUCCESS_RESPONSE));

        assertThat(gateway.search(VECTOR, VECTOR_ONLY, budget)).hasSize(1);

        var sent = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).sendAsync(sent.capture(), any());
        assertThat(sent.getAllValues()).extracting(request -> request.timeout().orElseThrow())
                .containsExactly(Duration.ofSeconds(15), Duration.ofMillis(1500));
    }

    @Test
    void rejectsResponseThatArrivedAfterTheDeadline() throws Exception {
        var client = mock(HttpClient.class);
        var gateway = gateway(client);
        var nanos = new AtomicLong();
        var budget = budgetWithClock(Duration.ofSeconds(1), nanos::get);
        when(client.<String>sendAsync(any(), any())).thenAnswer(call -> {
            nanos.set(Duration.ofSeconds(1).toNanos());
            return completedResponse(200, SUCCESS_RESPONSE);
        });
        assertThatThrownBy(() -> gateway.search(VECTOR, VECTOR_ONLY, budget))
                .isInstanceOfSatisfying(RagRetrievalException.class,
                        ex -> assertThat(ex.getDiagnosticCode()).isEqualTo("SEARCH_TIMEOUT"));
        verify(client).sendAsync(any(), any());
    }

    private ElasticsearchRetrievalCandidateGateway gateway(HttpClient client) {
        var properties = new RagAiProperties();
        properties.getElasticsearch().setUrl("http://example.test");
        properties.getEmbedding().setDimension(2);
        return new ElasticsearchRetrievalCandidateGateway(properties, new ObjectMapper(), client);
    }

    @SuppressWarnings("unchecked")
    private CompletableFuture<HttpResponse<String>> completedResponse(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return CompletableFuture.completedFuture(response);
    }

    @Test
    void hybridUsesBothSearchesAndKeepsRawRrfScoresBelowVectorThreshold() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String response = "{\"responses\":[" + SUCCESS_RESPONSE + "," + SUCCESS_RESPONSE + "]}";
        var gateway = gateway(200, response, path, body);
        var service = new LegalRetrievalService(new EmbeddingGateway() {
            public List<Double> embed(String question) { return List.of(.1, .2); }
            public int expectedDimension() { return 2; }
        }, gateway);
        var result = service.retrieve(new RagRetrievalRequest(
                "申请材料", 5, .55, "CN", java.time.LocalDate.of(2026, 12, 26)));
        assertThat(path.get()).endsWith("/_msearch");
        assertThat(body.get()).endsWith("\n").contains("knn", "multi_match", "申请材料");
        var lines = body.get().lines().toList();
        assertThat(lines).hasSize(4);
        assertThat(lines.get(3)).contains("content", "source_title", "section", "article_no");
        var mapper = new ObjectMapper();
        var publishedFilter = mapper.readTree("{\"term\":{\"document_status\":\"PUBLISHED\"}}");
        assertThat(mapper.readTree(lines.get(1)).path("knn").path("filter")).isEqualTo(publishedFilter);
        assertThat(mapper.readTree(lines.get(3)).path("query").path("bool").path("filter"))
                .containsExactly(publishedFilter);
        assertThat(mapper.readTree(lines.get(3)).path("query").path("bool").path("must").path("multi_match").path("query").asText())
                .isEqualTo("申请材料");
        assertThat(result.hits()).singleElement().satisfies(hit ->
                assertThat(hit.score()).isEqualTo(2.0 / 61));
    }

    @Test
    void enabledLongQuestionChangesOnlyLexicalSearchAndDoesNotOpenVectorGate() throws Exception {
        String question = "公司一直没有与我签劳动合同，".repeat(6) + "《劳动合同法》第82条适用吗？";
        AtomicReference<String> body = new AtomicReference<>();
        String response = "{\"responses\":[" + SUCCESS_RESPONSE.replace("0.91", "0.549")
                + "," + SUCCESS_RESPONSE + "]}";
        var ai = startServer(200, response, new AtomicReference<>(), body);
        var agent = new AgentProperties();
        agent.setBm25LongQueryEnabled(true);
        var mapper = new ObjectMapper();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AgentProperties.class, () -> agent);
            context.registerBean(RagAiProperties.class, () -> ai);
            context.registerBean(ObjectMapper.class, () -> mapper);
            context.register(RetrievalProperties.class, ElasticsearchRetrievalCandidateGateway.class);
            context.refresh();
            var gateway = context.getBean(RetrievalCandidateGateway.class);
            assertThat(gateway.search(List.of(.1, .2),
                    new RetrievalCandidateGateway.SearchSpec(20, question, .55))).isEmpty();
        }
        var lines = body.get().lines().toList();
        assertThat(lines).hasSize(4);
        assertThat(mapper.readTree(lines.get(1)).path("knn")).isEqualTo(mapper.readTree("""
                {"field":"content_vector","query_vector":[0.1,0.2],"k":20,"num_candidates":40,
                 "filter":{"term":{"document_status":"PUBLISHED"}}}
                """));
        assertThat(mapper.readTree(lines.get(3)).path("query").path("bool").path("filter"))
                .containsExactly(mapper.readTree("{\"term\":{\"document_status\":\"PUBLISHED\"}}"));
        assertThat(lines.get(3)).contains("\"should\"", "\"30%\"", "\"term\"", "第82条");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"timed_out\":true", "\"_shards\":{\"failed\":1}"})
    void rejectsIncompleteMultiSearchEvenWithTwoValidHitLists(String failure) throws Exception {
        String response = "{" + failure + ",\"responses\":[" + SUCCESS_RESPONSE + "," + SUCCESS_RESPONSE + "]}";
        var gateway = gateway(200, response, new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(List.of(.1, .2),
                new RetrievalCandidateGateway.SearchSpec(5, "查询", .55)))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("SEARCH_UNAVAILABLE");
    }

    @Test
    void rejectsPartialMultiSearchWithoutDisclosingProviderBody() throws Exception {
        String response = "{\"responses\":[" + SUCCESS_RESPONSE
                + ",{\"status\":503,\"error\":\"private upstream\"}]}";
        var gateway = gateway(200, response, new AtomicReference<>(), new AtomicReference<>());
        assertThatThrownBy(() -> gateway.search(List.of(.1, .2),
                new RetrievalCandidateGateway.SearchSpec(5, "private question", .55)))
                .isInstanceOf(RagRetrievalException.class)
                .hasMessageNotContaining("private")
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("SEARCH_UNAVAILABLE");
    }

    @Test
    void blocksStrongLexicalHitsWhenEveryVectorIsBelowThreshold() throws Exception {
        String response = "{\"responses\":[" + SUCCESS_RESPONSE.replace("0.91", "0.2")
                + "," + SUCCESS_RESPONSE.replace("0.91", "24.5") + "]}";
        var gateway = gateway(200, response, new AtomicReference<>(), new AtomicReference<>());
        var result = gateway.search(List.of(.1, .2),
                new RetrievalCandidateGateway.SearchSpec(5, "申请", .55));
        assertThat(result).isEmpty();
    }

    @Test
    void emptyVectorChannelCannotBeReplacedByKeywords() throws Exception {
        String response = "{\"responses\":[{\"hits\":{\"hits\":[]}}," + SUCCESS_RESPONSE + "]}";
        var gateway = gateway(200, response, new AtomicReference<>(), new AtomicReference<>());
        assertThat(gateway.search(List.of(.1, .2),
                new RetrievalCandidateGateway.SearchSpec(5, "查询", .55))).isEmpty();
    }

    @Test
    void vectorAtThresholdOpensGateForAdditionalLexicalHits() throws Exception {
        String response = "{\"responses\":[" + SUCCESS_RESPONSE.replace("0.91", "0.55")
                + "," + SUCCESS_RESPONSE.replace("\"chunk_ref_id\": 11", "\"chunk_ref_id\": 12") + "]}";
        var gateway = gateway(200, response, new AtomicReference<>(), new AtomicReference<>());
        var result = gateway.search(List.of(.1, .2), new RetrievalCandidateGateway.SearchSpec(5, "查询", .55));
        assertThat(result).extracting(RetrievalCandidate::chunkRefId).containsExactly(11L, 12L);
        assertThat(result).extracting(RetrievalCandidate::score).containsOnly(1.0 / 61);
    }

    @Test
    void sendsKnnRequestAndParsesCandidates() throws Exception {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200, SUCCESS_RESPONSE, capturedPath, capturedBody);

        List<RetrievalCandidate> result = gateway.search(List.of(0.1, 0.2), 8);

        assertThat(result).singleElement().satisfies(candidate -> {
            assertThat(candidate.chunkRefId()).isEqualTo(11L);
            assertThat(candidate.documentVersionId()).isEqualTo(22L);
            assertThat(candidate.score()).isEqualTo(0.91);
            assertThat(candidate.quote()).isEqualTo("引用正文");
        });
        assertThat(capturedPath.get()).isEqualTo("/es/formal-law-v1/_search");
        assertThat(capturedBody.get()).contains("\"knn\"");
        assertThat(capturedBody.get()).contains("\"content_vector\"");
        assertThat(capturedBody.get()).contains("\"k\":8");
        var mapper = new ObjectMapper();
        assertThat(mapper.readTree(capturedBody.get()).path("knn").path("filter"))
                .isEqualTo(mapper.readTree("{\"term\":{\"document_status\":\"PUBLISHED\"}}"));
    }

    @Test
    void rejectsWrongVectorDimensionBeforeSending() throws Exception {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200, SUCCESS_RESPONSE, capturedPath, new AtomicReference<>());

        assertThatThrownBy(() -> gateway.search(List.of(0.1, 0.2, 0.3), 8))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
        assertThat(capturedPath.get()).isNull();
    }

    @Test
    void rejectsNonFiniteVectorBeforeSending() throws Exception {
        AtomicReference<String> capturedPath = new AtomicReference<>();
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200, SUCCESS_RESPONSE, capturedPath, new AtomicReference<>());

        assertThatThrownBy(() -> gateway.search(
                List.of(0.1, Double.NEGATIVE_INFINITY), 8))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_INVALID_VALUE");
        assertThat(capturedPath.get()).isNull();
    }


    @Test
    void rejectsHitWithoutChunkReferenceId() throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200,
                SUCCESS_RESPONSE.replace("\"chunk_ref_id\": 11,", ""),
                new AtomicReference<>(),
                new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    @Test
    void rejectsHitWithoutDocumentVersionId() throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200,
                SUCCESS_RESPONSE.replace("\"document_version_id\": 22,", ""),
                new AtomicReference<>(),
                new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    @Test
    void rejectsHitWithoutOtherRequiredSourceFields() throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200,
                SUCCESS_RESPONSE.replace("\"document_status\": \"PUBLISHED\",", ""),
                new AtomicReference<>(),
                new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void mapsAuthenticationFailuresToConfigurationError(int status) throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                status, "", new AtomicReference<>(), new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_CONFIGURATION_ERROR");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404})
    void mapsOtherClientErrorsToProtocolError(int status) throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                status, "", new AtomicReference<>(), new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 503})
    void mapsTransientAndServerErrorsToSearchUnavailable(int status) throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                status, "", new AtomicReference<>(), new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ftp://example.test/es",
            "localhost:9200",
            "http:///es",
            "http://localhost:0",
            "http://localhost:65536",
            "http://localhost:99999"
    })
    void rejectsInvalidSearchBaseUrisAsConfigurationErrors(String url) {
        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setUrl(url);
        ElasticsearchRetrievalCandidateGateway gateway =
                new ElasticsearchRetrievalCandidateGateway(
                        properties, new ObjectMapper());

        assertDiagnosticCode(gateway, "SEARCH_CONFIGURATION_ERROR");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "_hidden", "UPPERCASE", "formal/law",
            "formal law"})
    void rejectsBlankOrUnsafeFormalIndexNames(String indexName) {
        assertUnsafeIndexName(indexName);
    }

    @Test
    void rejectsFormalIndexNamesLongerThan128Characters() {
        assertUnsafeIndexName("a".repeat(129));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsNonPositiveChunkReferenceIds(long id) throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200,
                SUCCESS_RESPONSE.replace("\"chunk_ref_id\": 11",
                        "\"chunk_ref_id\": " + id),
                new AtomicReference<>(),
                new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsNonPositiveDocumentVersionIds(long id) throws Exception {
        ElasticsearchRetrievalCandidateGateway gateway = gateway(
                200,
                SUCCESS_RESPONSE.replace("\"document_version_id\": 22",
                        "\"document_version_id\": " + id),
                new AtomicReference<>(),
                new AtomicReference<>());

        assertDiagnosticCode(gateway, "SEARCH_PROTOCOL_ERROR");
    }

    private void assertUnsafeIndexName(String indexName) {
        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setUrl("http://example.test");
        properties.getElasticsearch().setKnowledgeIndex(indexName);
        ElasticsearchRetrievalCandidateGateway gateway =
                new ElasticsearchRetrievalCandidateGateway(
                        properties, new ObjectMapper());

        assertDiagnosticCode(gateway, "SEARCH_CONFIGURATION_ERROR");
    }

    private ElasticsearchRetrievalCandidateGateway gateway(
            int status,
            String responseBody,
            AtomicReference<String> capturedPath,
            AtomicReference<String> capturedBody
    ) throws IOException {
        return new ElasticsearchRetrievalCandidateGateway(
                startServer(status, responseBody, capturedPath, capturedBody), new ObjectMapper());
    }

    private RagAiProperties startServer(
            int status,
            String responseBody,
            AtomicReference<String> capturedPath,
            AtomicReference<String> capturedBody
    ) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/es", exchange ->
                respond(exchange, status, responseBody, capturedPath, capturedBody));
        server.start();

        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setUrl(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/es/");
        properties.getElasticsearch().setKnowledgeIndex("formal-law-v1");
        properties.getEmbedding().setDimension(2);
        return properties;
    }

    private void respond(
            HttpExchange exchange,
            int status,
            String responseBody,
            AtomicReference<String> capturedPath,
            AtomicReference<String> capturedBody
    ) throws IOException {
        capturedPath.set(exchange.getRequestURI().getPath());
        requests.incrementAndGet();
        capturedBody.set(new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void assertDiagnosticCode(
            ElasticsearchRetrievalCandidateGateway gateway,
            String diagnosticCode
    ) {
        assertThatThrownBy(() -> gateway.search(List.of(0.1, 0.2), 8))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo(diagnosticCode);
    }
}
