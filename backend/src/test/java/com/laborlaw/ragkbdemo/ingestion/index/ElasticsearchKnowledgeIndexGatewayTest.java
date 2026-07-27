package com.laborlaw.ragkbdemo.ingestion.index;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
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
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class ElasticsearchKnowledgeIndexGatewayTest {
    private static final String RESPONSE_BODY_MARKER =
            "response-body-marker-should-never-escape";
    private static final String SECRET_CONTENT =
            "private-document-content-should-never-escape";
    private static final String SECRET_PASSWORD =
            "private-password-should-never-escape";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<CapturedRequest> requests = new ArrayList<>();
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void performsFormalIndexLifecycleWithExpectedMappingAndStatuses()
            throws Exception {
        startServer((exchange, requestNumber) -> {
            if ("HEAD".equals(exchange.getRequestMethod())) {
                respond(exchange, 404, "");
            } else {
                respond(exchange, 201, RESPONSE_BODY_MARKER);
            }
        });
        ElasticsearchKnowledgeIndexGateway gateway = gateway(serverUrl(), 2560);

        gateway.initialize();
        gateway.stage(List.of(document(
                "kb-v22-c0-a1b2c3d4e5f6", "INGESTING",
                java.util.Collections.nCopies(2048, 0.1))));
        gateway.activate(List.of("kb-v22-c0-a1b2c3d4e5f6"));
        gateway.supersede(List.of("kb-v21-c0-f6e5d4c3b2a1"));
        gateway.delete(List.of("kb-v22-c0-a1b2c3d4e5f6"));

        assertThat(requests).extracting(CapturedRequest::method)
                .containsExactly("HEAD", "PUT", "PUT", "POST", "POST", "DELETE");
        assertThat(requests).extracting(CapturedRequest::path)
                .containsExactly(
                        "/formal-law-v1",
                        "/formal-law-v1",
                        "/formal-law-v1/_doc/kb-v22-c0-a1b2c3d4e5f6",
                        "/formal-law-v1/_update/kb-v22-c0-a1b2c3d4e5f6",
                        "/formal-law-v1/_update/kb-v21-c0-f6e5d4c3b2a1",
                        "/formal-law-v1/_doc/kb-v22-c0-a1b2c3d4e5f6");

        JsonNode mapping = objectMapper.readTree(requests.get(1).body())
                .at("/mappings/properties");
        assertThat(mapping.fieldNames()).toIterable().containsExactly(
                "chunk_ref_id",
                "document_version_id",
                "ingestion_job_id",
                "document_status",
                "jurisdiction_code",
                "source_title",
                "source_label",
                "section",
                "article_no",
                "source_url",
                "content",
                "content_vector",
                "authority_level",
                "effective_from",
                "effective_to");
        assertThat(mapping.at("/content_vector/type").asText())
                .isEqualTo("dense_vector");
        assertThat(mapping.at("/content_vector/dims").asInt()).isEqualTo(2048);
        assertThat(mapping.at("/content_vector/index").asBoolean()).isTrue();
        assertThat(mapping.at("/content_vector/similarity").asText())
                .isEqualTo("cosine");
        assertThat(mapping.at("/source_title/fields/keyword/ignore_above").asInt())
                .isEqualTo(256);
        assertThat(mapping.at("/effective_from/format").asText())
                .isEqualTo("strict_date_optional_time||epoch_millis");

        JsonNode staged = objectMapper.readTree(requests.get(2).body());
        assertThat(staged.path("chunk_ref_id").asLong()).isEqualTo(11L);
        assertThat(staged.path("document_version_id").asLong()).isEqualTo(22L);
        assertThat(staged.path("ingestion_job_id").asLong()).isEqualTo(33L);
        assertThat(staged.path("document_status").asText())
                .isEqualTo("INGESTING");
        assertThat(staged.path("jurisdiction_code").asText()).isEqualTo("CN");
        assertThat(staged.path("source_title").asText())
                .isEqualTo("中华人民共和国劳动合同法");
        assertThat(staged.path("source_label").asText())
                .isEqualTo("legacy-import");
        assertThat(staged.path("section").asText()).isEqualTo("第一章");
        assertThat(staged.path("article_no").asText()).isEqualTo("第一条");
        assertThat(staged.path("source_url").asText())
                .isEqualTo("https://example.test/law");
        assertThat(staged.path("content").asText()).isEqualTo(SECRET_CONTENT);
        assertThat(staged.path("content_vector")).hasSize(2048);
        assertThat(staged.path("content_vector")).allSatisfy(
                value -> assertThat(value.asDouble()).isEqualTo(0.1));
        assertThat(staged.path("authority_level").asInt()).isEqualTo(1);
        assertThat(staged.path("effective_from").asText())
                .isEqualTo("2020-01-01");
        assertThat(staged.path("effective_to").isNull()).isTrue();
        assertThat(requests.get(2).body())
                .doesNotContain("password", "api-key", SECRET_PASSWORD);

        assertThat(objectMapper.readTree(requests.get(3).body())
                .at("/doc/document_status").asText()).isEqualTo("PUBLISHED");
        assertThat(objectMapper.readTree(requests.get(4).body())
                .at("/doc/document_status").asText()).isEqualTo("SUPERSEDED");
        assertThat(requests).allSatisfy(request ->
                assertThat(request.authorization()).isEqualTo(
                        "Basic " + Base64.getEncoder().encodeToString(
                                ("formal-user:" + SECRET_PASSWORD)
                                        .getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void initializeStopsAfterHeadWhenFormalIndexAlreadyExists() throws Exception {
        startServer((exchange, requestNumber) -> respond(exchange, 200, ""));

        gateway(serverUrl(), 3).initialize();

        assertThat(requests).extracting(CapturedRequest::method)
                .containsExactly("HEAD");
    }

    @Test
    void initializeAcceptsConcurrentResourceAlreadyExistsResponse()
            throws Exception {
        startServer((exchange, requestNumber) -> {
            if ("HEAD".equals(exchange.getRequestMethod())) {
                respond(exchange, 404, "");
                return;
            }
            respond(
                    exchange,
                    400,
                    "{\"error\":{\"type\":"
                            + "\"resource_already_exists_exception\"}}");
        });

        gateway(serverUrl(), 3).initialize();

        assertThat(requests).extracting(CapturedRequest::method)
                .containsExactly("HEAD", "PUT");
    }

    @Test
    void stageRejectsDocumentsOutsideIngestingStateBeforeSending() throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, 201, RESPONSE_BODY_MARKER));
        ElasticsearchKnowledgeIndexGateway gateway = gateway(serverUrl(), 3);

        assertThatThrownBy(() ->
                gateway.stage(List.of(document("unsafe-id", "PUBLISHED"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("staged documents must be INGESTING");
        assertThat(requests).isEmpty();
    }

    @Test
    void stageRejectsWrongVectorDimensionBeforeSending() throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, 201, RESPONSE_BODY_MARKER));
        ElasticsearchKnowledgeIndexGateway gateway = gateway(serverUrl(), 3);

        assertThatThrownBy(() -> gateway.stage(List.of(document(
                "wrong-dimension", "INGESTING", List.of(0.1, 0.2)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("contentVector dimension must match the index dimension");
        assertThat(requests).isEmpty();
    }


    @Test
    void formalDocumentRequiresIdentifierPositiveIdsContentAndVector() {
        assertThatThrownBy(() -> new KnowledgeIndexDocument(
                " ", 11, 22, 33, "INGESTING", "CN", "title", "label",
                null, null, null, "content", List.of(0.1), 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("esDocumentId must not be blank");
        assertThatThrownBy(() -> new KnowledgeIndexDocument(
                "id", 0, 22, 33, "INGESTING", "CN", "title", "label",
                null, null, null, "content", List.of(0.1), 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("formal IDs must be positive");
        assertThatThrownBy(() -> new KnowledgeIndexDocument(
                "id", 11, 22, 33, "INGESTING", "CN", "title", "label",
                null, null, null, " ", List.of(0.1), 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("content must not be blank");
        assertThatThrownBy(() -> new KnowledgeIndexDocument(
                "id", 11, 22, 33, "INGESTING", "CN", "title", "label",
                null, null, null, "content", null, 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("contentVector must not be empty");
        assertThatThrownBy(() -> new KnowledgeIndexDocument(
                "id", 11, 22, 33, "INGESTING", "CN", "title", "label",
                null, null, null, "content",
                List.of(0.1, Double.NaN), 1, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("contentVector values must be finite numbers");
        assertThatThrownBy(() -> document(
                "infinite", "INGESTING", List.of(0.1, Double.POSITIVE_INFINITY)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("contentVector values must be finite numbers");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "ftp://example.test", "localhost:9200",
            "http:///missing-host", "http://localhost:0",
            "http://localhost:65536", "http://localhost:99999"})
    void rejectsMissingOrInvalidBaseUrl(String url) {
        assertDiagnosticCode(
                gateway(url, 3)::initialize, "INDEX_CONFIGURATION_ERROR");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://user:password@example.test",
            "https://example.test/es?token=secret",
            "https://example.test/es#private"
    })
    void rejectsBaseUrlCredentialsQueryAndFragmentWithoutLeakingThem(String url) {
        KnowledgeIndexException exception = exceptionFrom(
                gateway(url, 3)::initialize);

        assertThat(exception.getDiagnosticCode())
                .isEqualTo("INDEX_CONFIGURATION_ERROR");
        assertSafe(exception, "user", "password", "token", "secret", "private",
                url);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "_hidden", "UPPERCASE", "formal/law",
            "formal law"})
    void rejectsBlankOrUnsafeFormalIndexName(String indexName) {
        assertUnsafeIndexName(indexName);
    }

    @Test
    void rejectsFormalIndexNameLongerThan128Characters() {
        assertUnsafeIndexName("a".repeat(129));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void mapsAuthenticationFailuresToConfigurationError(int status)
            throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, status, RESPONSE_BODY_MARKER));

        assertDiagnosticCode(
                () -> gateway(serverUrl(), 3).stage(
                        List.of(document("doc-auth", "INGESTING"))),
                "INDEX_CONFIGURATION_ERROR");
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 503})
    void mapsTransientAndServerFailuresToUnavailable(int status)
            throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, status, RESPONSE_BODY_MARKER));

        assertDiagnosticCode(
                () -> gateway(serverUrl(), 3).stage(
                        List.of(document("doc-transient", "INGESTING"))),
                "INDEX_UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 409, 422})
    void mapsOtherClientFailuresToProtocolError(int status) throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, status, RESPONSE_BODY_MARKER));

        assertDiagnosticCode(
                () -> gateway(serverUrl(), 3).stage(
                        List.of(document("doc-protocol", "INGESTING"))),
                "INDEX_PROTOCOL_ERROR");
    }

    @Test
    void acceptsSuccessfulMutationWithoutParsingResponseBody() throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, 201, "{not-json:" + RESPONSE_BODY_MARKER));

        gateway(serverUrl(), 3).stage(
                List.of(document("doc-success", "INGESTING")));

        assertThat(requests).hasSize(1);
    }

    @Test
    void statusMutationRejectsNullDocumentIdWithControlledArgumentError() {
        List<String> ids = new ArrayList<>();
        ids.add("doc-one");
        ids.add(null);
        ElasticsearchKnowledgeIndexGateway gateway = gateway(
                "http://example.test", 3);

        assertThatThrownBy(() -> gateway.activate(ids))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("documentIds must not contain blanks");
    }

    @Test
    void serializationFailureIsSanitizedWithoutRetainingSensitiveCause() {
        ObjectMapper failingMapper = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value)
                    throws JsonProcessingException {
                throw new IllegalArgumentException(
                        SECRET_CONTENT + " [0.1, 0.2, 0.3]");
            }
        };
        ElasticsearchKnowledgeIndexGateway gateway =
                new ElasticsearchKnowledgeIndexGateway(
                        properties("http://example.test", 3), failingMapper);

        KnowledgeIndexException exception = exceptionFrom(() -> gateway.stage(
                List.of(document("doc-serialization", "INGESTING"))));

        assertThat(exception.getDiagnosticCode())
                .isEqualTo("INDEX_PROTOCOL_ERROR");
        assertThat(exception).hasNoCause();
        assertSafe(exception, SECRET_CONTENT, "[0.1, 0.2, 0.3]");
    }

    @Test
    void partialStageFailureStopsAtFirstFailedDocumentAndReportsSafeCode()
            throws Exception {
        startServer((exchange, requestNumber) -> respond(
                exchange,
                requestNumber == 2 ? 500 : 201,
                RESPONSE_BODY_MARKER));
        ElasticsearchKnowledgeIndexGateway gateway = gateway(serverUrl(), 3);

        KnowledgeIndexException exception = exceptionFrom(() -> gateway.stage(
                List.of(
                        document("doc-one", "INGESTING"),
                        document("doc-two", "INGESTING"),
                        document("doc-three", "INGESTING"))));

        assertThat(exception.getDiagnosticCode()).isEqualTo("INDEX_UNAVAILABLE");
        assertThat(requests).extracting(CapturedRequest::path)
                .containsExactly(
                        "/formal-law-v1/_doc/doc-one",
                        "/formal-law-v1/_doc/doc-two");
        assertSafe(exception, SECRET_CONTENT, "[0.1, 0.2, 0.3]",
                RESPONSE_BODY_MARKER, SECRET_PASSWORD);
    }

    @Test
    void deleteToleratesNotFound() throws Exception {
        startServer((exchange, requestNumber) ->
                respond(exchange, 404, RESPONSE_BODY_MARKER));

        gateway(serverUrl(), 3).delete(List.of("missing-document"));

        assertThat(requests).extracting(CapturedRequest::method)
                .containsExactly("DELETE");
    }

    @Test
    void connectionFailureIsUnavailableAndDoesNotRetainSensitiveCause()
            throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        String url = "http://127.0.0.1:" + unusedPort;
        ElasticsearchKnowledgeIndexGateway gateway = gateway(url, 3);

        KnowledgeIndexException exception = exceptionFrom(() -> gateway.stage(
                List.of(document("doc-connect", "INGESTING"))));

        assertThat(exception.getDiagnosticCode()).isEqualTo("INDEX_UNAVAILABLE");
        assertSafe(exception, url, SECRET_CONTENT, "[0.1, 0.2, 0.3]",
                SECRET_PASSWORD);
        assertThat(exception).hasNoCause();
    }

    private void assertUnsafeIndexName(String indexName) {
        RagAiProperties properties = properties("http://example.test", 3);
        properties.getElasticsearch().setKnowledgeIndex(indexName);
        ElasticsearchKnowledgeIndexGateway gateway =
                new ElasticsearchKnowledgeIndexGateway(
                        properties, objectMapper);

        assertDiagnosticCode(
                gateway::initialize, "INDEX_CONFIGURATION_ERROR");
    }

    private ElasticsearchKnowledgeIndexGateway gateway(
            String url,
            int dimension
    ) {
        return new ElasticsearchKnowledgeIndexGateway(
                properties(url, dimension), objectMapper);
    }

    private RagAiProperties properties(String url, int dimension) {
        RagAiProperties properties = new RagAiProperties();
        RagAiProperties.Elasticsearch elasticsearch =
                new RagAiProperties.Elasticsearch();
        elasticsearch.setUrl(url);
        elasticsearch.setUsername("formal-user");
        elasticsearch.setPassword(SECRET_PASSWORD);
        elasticsearch.setKnowledgeIndex("formal-law-v1");
        properties.setElasticsearch(elasticsearch);
        properties.getEmbedding().setDimension(dimension);
        return properties;
    }

    private KnowledgeIndexDocument document(String id, String status) {
        return document(id, status, List.of(0.1, 0.2, 0.3));
    }

    private KnowledgeIndexDocument document(
            String id,
            String status,
            List<Double> vector
    ) {
        return new KnowledgeIndexDocument(
                id,
                11L,
                22L,
                33L,
                status,
                "CN",
                "中华人民共和国劳动合同法",
                "legacy-import",
                "第一章",
                "第一条",
                "https://example.test/law",
                SECRET_CONTENT,
                vector,
                1,
                LocalDate.of(2020, 1, 1),
                null);
    }

    private void startServer(Responder responder) throws IOException {
        AtomicInteger requestNumber = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(new CapturedRequest(
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestMethod(),
                    new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8),
                    exchange.getRequestHeaders().getFirst("Authorization")));
            responder.respond(exchange, requestNumber.incrementAndGet());
        });
        server.start();
    }

    private String serverUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void respond(HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private void assertDiagnosticCode(
            ThrowingOperation operation,
            String diagnosticCode
    ) {
        assertThatThrownBy(operation::run)
                .isInstanceOf(KnowledgeIndexException.class)
                .extracting(ex ->
                        ((KnowledgeIndexException) ex).getDiagnosticCode())
                .isEqualTo(diagnosticCode);
    }

    private KnowledgeIndexException exceptionFrom(ThrowingOperation operation) {
        Throwable thrown = catchThrowable(operation::run);
        assertThat(thrown).isInstanceOf(KnowledgeIndexException.class);
        return (KnowledgeIndexException) thrown;
    }

    private void assertSafe(Throwable throwable, String... secrets) {
        StringBuilder chain = new StringBuilder();
        Throwable current = throwable;
        while (current != null) {
            chain.append(current.getClass().getName())
                    .append(':')
                    .append(current.getMessage())
                    .append('\n');
            current = current.getCause();
        }
        assertThat(chain.toString()).doesNotContain(secrets);
    }

    @FunctionalInterface
    private interface Responder {
        void respond(HttpExchange exchange, int requestNumber)
                throws IOException;
    }

    @FunctionalInterface
    private interface ThrowingOperation {
        void run() throws Exception;
    }

    private record CapturedRequest(
            String path,
            String method,
            String body,
            String authorization
    ) {
    }
}
