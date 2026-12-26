package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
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
        assertThat(result.hits()).singleElement().satisfies(hit ->
                assertThat(hit.score()).isEqualTo(2.0 / 61));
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
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/es", exchange ->
                respond(exchange, status, responseBody, capturedPath, capturedBody));
        server.start();

        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setUrl(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/es/");
        properties.getElasticsearch().setKnowledgeIndex("formal-law-v1");
        properties.getEmbedding().setDimension(2);
        return new ElasticsearchRetrievalCandidateGateway(
                properties, new ObjectMapper());
    }

    private void respond(
            HttpExchange exchange,
            int status,
            String responseBody,
            AtomicReference<String> capturedPath,
            AtomicReference<String> capturedBody
    ) throws IOException {
        capturedPath.set(exchange.getRequestURI().getPath());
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
