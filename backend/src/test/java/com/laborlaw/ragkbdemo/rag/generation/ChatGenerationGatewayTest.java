package com.laborlaw.ragkbdemo.rag.generation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.ProtocolException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatGenerationGatewayTest {

    private static final String RESPONSE_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "conclusion_summary": {"type": "string"}
              },
              "required": ["conclusion_summary"],
              "additionalProperties": false
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private final AtomicReference<CapturedRequest> capturedRequest = new AtomicReference<>();

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        Thread.interrupted();
    }

    @Test
    void requestRejectsBlankRequiredFields() {
        assertThatThrownBy(() -> request(" ", "问题", List.of("依据"), RESPONSE_SCHEMA, "req-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("systemPrompt must not be blank");
        assertThatThrownBy(() -> request("system", " ", List.of("依据"), RESPONSE_SCHEMA, "req-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("question must not be blank");
        assertThatThrownBy(() -> request("system", "问题", List.of("依据"), " ", "req-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("responseSchema must not be blank");
        assertThatThrownBy(() -> request("system", "问题", List.of("依据"), RESPONSE_SCHEMA, " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("requestId must not be blank");
    }

    @Test
    void requestDefensivelyCopiesContextBlocks() {
        List<String> context = new ArrayList<>(List.of("依据一"));

        ChatGenerationRequest request =
                request(" system ", " question ", context, " {} ", " req-1 ");
        context.add("依据二");

        assertThat(request.systemPrompt()).isEqualTo("system");
        assertThat(request.question()).isEqualTo("question");
        assertThat(request.responseSchema()).isEqualTo("{}");
        assertThat(request.requestId()).isEqualTo("req-1");
        assertThat(request.contextBlocks()).containsExactly("依据一");
        assertThatThrownBy(() -> request.contextBlocks().add("依据三"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void generateSendsOpenAiCompatibleRequestAndParsesResponse() throws Exception {
        startServer(200, """
                {
                  "model": "qwen2.5:7b",
                  "choices": [
                    {
                      "finish_reason": "stop",
                      "message": {"content": "{\\"conclusion_summary\\":\\"可主张工资\\"}"}
                    }
                  ],
                  "usage": {"prompt_tokens": 12, "completion_tokens": 8}
                }
                """);
        RagAiProperties properties = properties(baseUrl() + "/v1", "qwen2.5:7b", null);
        properties.getChat().setStructuredOutputMode(
                RagAiProperties.StructuredOutputMode.JSON_SCHEMA);
        ChatGenerationGateway gateway = gateway(properties);

        ChatGenerationResponse response = gateway.generate(
                request("system prompt", "question text", List.of("context one", "context two"),
                        RESPONSE_SCHEMA, "req-42"));

        assertThat(response.rawText()).contains("conclusion_summary");
        assertThat(response.modelName()).isEqualTo("qwen2.5:7b");
        assertThat(response.finishReason()).isEqualTo("stop");
        assertThat(response.inputTokens()).isEqualTo(12);
        assertThat(response.outputTokens()).isEqualTo(8);

        CapturedRequest captured = capturedRequest.get();
        assertThat(captured.path()).isEqualTo("/v1/chat/completions");
        assertThat(captured.method()).isEqualTo("POST");
        assertThat(captured.requestId()).isEqualTo("req-42");
        assertThat(captured.authorization()).isNull();

        JsonNode body = objectMapper.readTree(captured.body());
        assertThat(body.path("model").asText()).isEqualTo("qwen2.5:7b");
        assertThat(body.path("stream").asBoolean()).isFalse();
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("system");
        assertThat(body.path("messages").get(0).path("content").asText()).isEqualTo("system prompt");
        assertThat(body.path("messages").get(1).path("role").asText()).isEqualTo("user");
        assertThat(body.path("messages").get(1).path("content").asText())
                .contains("context one", "context two", "question text");
        assertThat(body.path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(body.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(body.path("response_format").path("json_schema").path("schema").path("type").asText())
                .isEqualTo("object");
    }

    @Test
    void sendsJsonObjectAndSchemaInstructionForZhipuCompatibleMode() throws Exception {
        startServer(200, successResponse());
        RagAiProperties properties = properties(baseUrl() + "/v1", "chat-model", null);
        properties.getChat().setStructuredOutputMode(
                RagAiProperties.StructuredOutputMode.JSON_OBJECT);
        ChatGenerationGateway gateway = gateway(properties);
        String responseSchema = """
                {"type":"object","properties":{"conclusionSummary":{"type":"string"}}}
                """;

        gateway.generate(request("system prompt", "question text", List.of("context"),
                responseSchema, "req-zhipu"));

        JsonNode body = objectMapper.readTree(capturedRequest.get().body());
        assertThat(body.at("/response_format/type").asText())
                .isEqualTo("json_object");
        assertThat(body.path("response_format").has("json_schema")).isFalse();
        assertThat(body.at("/messages/0/content").asText())
                .contains("\"conclusionSummary\"")
                .contains("\u53ea\u8fd4\u56de\u4e00\u4e2a JSON \u5bf9\u8c61");
    }

    @Test
    void generateUsesTrimmedBearerApiKeyWithoutPuttingItInBody() throws Exception {
        startServer(200, successResponse());
        ChatGenerationGateway gateway =
                gateway(properties(baseUrl() + "/v1/", "chat-model", "  top-secret-key  "));

        gateway.generate(validRequest());

        assertThat(capturedRequest.get().authorization()).isEqualTo("Bearer top-secret-key");
        assertThat(capturedRequest.get().body()).doesNotContain("top-secret-key");
    }

    @Test
    void retriesTransientStatusesWithTheSameRequestIdThenReturnsSuccess() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var ids = new java.util.concurrent.CopyOnWriteArrayList<String>();
        startServer(exchange -> {
            ids.add(exchange.getRequestHeaders().getFirst("X-Request-Id"));
            int call = attempts.incrementAndGet();
            respond(exchange, call == 1 ? 429 : call == 2 ? 503 : 200,
                    call < 3 ? "private provider" : successResponse());
        });
        var result = gateway(properties(baseUrl(), "chat-model", null)).generate(validRequest());
        assertThat(result.rawText()).contains("answer");
        assertThat(ids).hasSize(3).containsOnly(validRequest().requestId());
    }

    @ParameterizedTest
    @CsvSource({"408,3,CHAT_UNAVAILABLE","429,3,CHAT_RATE_LIMITED","503,3,CHAT_UNAVAILABLE",
            "401,1,CHAT_PROTOCOL_ERROR","400,1,CHAT_PROTOCOL_ERROR"})
    void stopsAtRetryLimitOrImmediatelyForPermanentFailure(int status, int expected, String code)
            throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        startServer(exchange -> {
            attempts.incrementAndGet();
            respond(exchange, status, "private provider");
        });
        assertSafeFailure(gateway(properties(baseUrl(), "chat-model", null)), code,
                "chat service returned a non-success status", "private provider", "question text");
        assertThat(attempts.get()).isEqualTo(expected);
    }

    @Test
    void generateMapsNonSuccessStatusToSafeHttpError() throws Exception {
        String sensitiveProviderBody = "provider body includes top-secret-key and question text";
        startServer(503, sensitiveProviderBody);
        ChatGenerationGateway gateway = gateway(properties(baseUrl(), "chat-model", "top-secret-key"));

        assertSafeFailure(gateway, "CHAT_UNAVAILABLE", "chat service returned a non-success status",
                sensitiveProviderBody, "top-secret-key", "question text");
    }

    @ParameterizedTest
    @CsvSource({
            "408,CHAT_UNAVAILABLE", "429,CHAT_RATE_LIMITED", "400,CHAT_PROTOCOL_ERROR",
            "499,CHAT_PROTOCOL_ERROR", "500,CHAT_UNAVAILABLE", "599,CHAT_UNAVAILABLE"
    })
    void generateMapsTheCompleteHttpStatusMatrix(int status, String diagnostic) throws Exception {
        startServer(status, "unsafe-provider-body");

        assertSafeFailure(gateway(properties(baseUrl(), "chat-model", null)), diagnostic,
                "chat service returned a non-success status", "unsafe-provider-body", "question text");
    }

    @Test
    void retriesNetworkAndTimeoutFailuresWithoutLeakingCauses() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        HttpClient client = new StubHttpClient() {
            @Override
            public <T> java.net.http.HttpResponse<T> send(java.net.http.HttpRequest request,
                    java.net.http.HttpResponse.BodyHandler<T> handler) throws IOException {
                if (calls.incrementAndGet() == 1) throw new IOException("private transport details");
                throw new java.net.http.HttpTimeoutException("private transport details");
            }
        };
        var gateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null), objectMapper, client, Duration.ofSeconds(1));
        assertSafeFailure(gateway, "CHAT_TIMEOUT", "chat service timed out", "private transport details");
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void sharedBudgetCapsEachAttemptAndIncludesBackoff() {
        List<HttpRequest> calls = new ArrayList<>();
        HttpClient client = new StubHttpClient() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                    throws IOException {
                calls.add(request);
                if (calls.size() == 1) throw new IOException("private transport details");
                throw new ProtocolException("private protocol details");
            }
        };
        ChatGenerationGateway gateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null), objectMapper, client, Duration.ofSeconds(30));
        RequestBudget budget = RequestBudget.start(Duration.ofSeconds(5));

        var failure = assertThrows(ChatGenerationException.class, () -> gateway.generate(validRequest(), budget));

        assertThat(failure.getDiagnosticCode()).isEqualTo("CHAT_PROTOCOL_ERROR");
        assertThat(calls).hasSize(2).allSatisfy(call ->
                assertThat(call.headers().firstValue("X-Request-Id")).contains(validRequest().requestId()));
        Duration first = calls.get(0).timeout().orElseThrow();
        assertThat(first).isLessThanOrEqualTo(Duration.ofSeconds(5));
        assertThat(calls.get(1).timeout().orElseThrow()).isLessThan(first.minusMillis(400));
    }

    @Test
    void skipsCallBelowOneMillisecondAndSkipsRetryWithoutTimeForBackoff() {
        List<HttpRequest> calls = new ArrayList<>();
        HttpClient client = new StubHttpClient() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                    throws IOException {
                calls.add(request);
                throw new IOException("private transport details");
            }
        };
        ChatGenerationGateway gateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null), objectMapper, client, Duration.ofMillis(50));

        for (Duration total : List.of(Duration.ofNanos(1), Duration.ofNanos(999_999), Duration.ofMillis(400))) {
            var failure = assertThrows(ChatGenerationException.class,
                    () -> gateway.generate(validRequest(), RequestBudget.start(total)));
            assertThat(failure.getDiagnosticCode()).isEqualTo("CHAT_TIMEOUT");
            assertNoSensitiveFailureEvidence(failure, "private transport details");
        }
        assertThat(calls).singleElement().satisfies(call ->
                assertThat(call.timeout()).contains(Duration.ofMillis(50)));
    }

    @Test
    void separateStagesKeepTheirOwnRequestIdsOnTheSameBudget() throws Exception {
        startServer(200, successResponse());
        ChatGenerationGateway gateway = gateway(properties(baseUrl(), "chat-model", null));
        RequestBudget budget = RequestBudget.start(Duration.ofSeconds(5));
        for (String stage : List.of("plan-12", "answer-12")) {
            gateway.generate(request("system", "question", List.of(), RESPONSE_SCHEMA, stage), budget);
            assertThat(capturedRequest.get().requestId()).isEqualTo(stage);
        }
    }

    @Test
    void doesNotRetryHttpProtocolFailuresAsTransportOutages() {
        List<HttpRequest> calls = new ArrayList<>();
        HttpClient client = new StubHttpClient() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                    throws IOException {
                calls.add(request);
                throw new ProtocolException("private protocol details");
            }
        };
        var gateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null), objectMapper, client, Duration.ofSeconds(1));

        assertSafeFailure(gateway, "CHAT_PROTOCOL_ERROR", "chat response is incompatible",
                "private protocol details");
        assertThat(calls).hasSize(1);
    }

    @Test
    void generateMapsIoExceptionToUnavailableWithoutLeakingTheCause() {
        ChatGenerationGateway gateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null), objectMapper,
                new FailingIOExceptionHttpClient(), Duration.ofSeconds(1));

        assertSafeFailure(gateway, "CHAT_UNAVAILABLE", "chat service is unavailable",
                "simulated-io-secret", "question text");
    }
    @Test
    void generateMapsMissingOrBlankOutputToEmptyResponse() throws Exception {
        startServer(200, "{\"choices\":[]}");
        ChatGenerationGateway gateway = gateway(properties(baseUrl(), "chat-model", null));

        assertSafeFailure(gateway, "CHAT_EMPTY_RESPONSE",
                "chat response did not contain a choice", "question text");

        server.stop(0);
        server = null;
        capturedRequest.set(null);
        startServer(200, """
                {"choices":[{"message":{"content":"  "}}]}
                """);

        assertSafeFailure(gateway(properties(baseUrl(), "chat-model", null)),
                "CHAT_EMPTY_RESPONSE", "chat response content was empty", "question text");
    }

    @Test
    void generateMapsMalformedOrIncompatibleJsonToSafeProtocolError() throws Exception {
        startServer(200, "{not-json");
        ChatGenerationGateway gateway = gateway(properties(baseUrl(), "chat-model", null));

        assertSafeFailure(gateway, "CHAT_PROTOCOL_ERROR",
                "chat response is incompatible", "{not-json", "question text");

        server.stop(0);
        server = null;
        capturedRequest.set(null);
        startServer(200, "{\"choices\":\"provider-secret\"}");

        assertSafeFailure(gateway(properties(baseUrl(), "chat-model", null)),
                "CHAT_PROTOCOL_ERROR", "chat response is incompatible",
                "provider-secret", "question text");
    }

    @Test
    void generateSanitizesMalformedRequestSchemaFailureCauseChain() {
        String schemaSecret = "SCHEMA_SECRET_8472";
        String promptSecret = "PROMPT_SECRET_8472";
        String questionSecret = "QUESTION_SECRET_8472";
        String apiKeySecret = "API_KEY_SECRET_8472";
        ChatGenerationGateway gateway = gateway(properties(
                "http://127.0.0.1:1/v1", "chat-model", apiKeySecret));
        ChatGenerationRequest request = request(
                promptSecret,
                questionSecret,
                List.of("context"),
                "{\"marker\":\"" + schemaSecret,
                "req-sensitive-schema");

        ChatGenerationException exception = assertThrows(
                ChatGenerationException.class,
                () -> gateway.generate(request));

        assertThat(exception.getDiagnosticCode()).isEqualTo("CHAT_PROTOCOL_ERROR");
        assertThat(exception).hasMessage("chat response is incompatible");
        assertThat(exception.getCause()).isNull();
        assertNoSensitiveFailureEvidence(
                exception, schemaSecret, promptSecret, questionSecret, apiKeySecret);
    }

    @Test
    void generateSanitizesMalformedProviderJsonFailureCauseChain() throws Exception {
        String providerSecret = "PROVIDER_BODY_SECRET_9361";
        String promptSecret = "PROMPT_SECRET_9361";
        String questionSecret = "QUESTION_SECRET_9361";
        String apiKeySecret = "API_KEY_SECRET_9361";
        startServer(200, "{not-json-" + providerSecret);
        ChatGenerationGateway gateway =
                gateway(properties(baseUrl(), "chat-model", apiKeySecret));
        ChatGenerationRequest request = request(
                promptSecret, questionSecret, List.of("context"),
                RESPONSE_SCHEMA, "req-sensitive-provider");

        ChatGenerationException exception = assertThrows(
                ChatGenerationException.class,
                () -> gateway.generate(request));

        assertThat(exception.getDiagnosticCode()).isEqualTo("CHAT_PROTOCOL_ERROR");
        assertThat(exception).hasMessage("chat response is incompatible");
        assertThat(exception.getCause()).isNull();
        assertNoSensitiveFailureEvidence(
                exception, providerSecret, promptSecret, questionSecret, apiKeySecret);
    }

    @Test
    void generateMapsTimeoutAndInterruptionToTimeoutAndRestoresInterrupt() throws Exception {
        startServer(exchange -> {
            try {
                Thread.sleep(200);
                respond(exchange, 200, successResponse());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                exchange.close();
            }
        });
        ChatGenerationGateway timeoutGateway =
                gateway(properties(baseUrl(), "chat-model", null), Duration.ofMillis(50));

        assertSafeFailure(timeoutGateway, "CHAT_TIMEOUT", "chat service timed out", "question text");

        HttpClient interruptingClient = new InterruptingHttpClient();
        ChatGenerationGateway interruptGateway = new OpenAiCompatibleChatGenerationGateway(
                properties("http://127.0.0.1:1", "chat-model", null),
                objectMapper,
                interruptingClient,
                Duration.ofSeconds(1));

        assertSafeFailure(interruptGateway, "CHAT_TIMEOUT",
                "chat request was interrupted", "question text");
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void generateRejectsMissingConfigurationBeforeSending() throws Exception {
        startServer(200, successResponse());
        RagAiProperties missingChat = new RagAiProperties();
        missingChat.setChat(null);

        assertSafeFailure(gateway(missingChat), "CHAT_CONFIGURATION_ERROR",
                "chat endpoint is not configured", "question text");
        assertThat(capturedRequest.get()).isNull();

        assertSafeFailure(gateway(properties(" ", "chat-model", null)),
                "CHAT_CONFIGURATION_ERROR", "chat endpoint is not configured", "question text");
        assertThat(capturedRequest.get()).isNull();

        assertSafeFailure(gateway(properties(baseUrl(), " ", null)),
                "CHAT_CONFIGURATION_ERROR", "chat endpoint is not configured", "question text");
        assertThat(capturedRequest.get()).isNull();
    }

    @Test
    void generateRejectsMalformedRelativeAndNonHttpEndpointsBeforeSending() throws Exception {
        startServer(200, successResponse());
        List<String> invalidEndpoints = List.of(
                "://broken-secret",
                "/v1",
                "localhost:8080/v1",
                "ftp://example.com/v1",
                "file:///tmp/v1",
                "http:///v1",
                "https://",
                "http://user:password@example.com/v1",
                baseUrl() + "/v1?token=provider-secret",
                baseUrl() + "/v1#provider-secret");

        for (String endpoint : invalidEndpoints) {
            assertSafeFailure(gateway(properties(endpoint, "chat-model", "top-secret-key")),
                    "CHAT_CONFIGURATION_ERROR", "chat endpoint is invalid",
                    endpoint, "top-secret-key", "question text");
        }
        assertThat(capturedRequest.get()).isNull();
    }

    private void assertSafeFailure(
            ChatGenerationGateway gateway,
            String code,
            String message,
            String... sensitiveValues
    ) {
        assertThatThrownBy(() -> gateway.generate(validRequest()))
                .isInstanceOfSatisfying(ChatGenerationException.class, exception -> {
                    assertThat(exception.getDiagnosticCode()).isEqualTo(code);
                    assertThat(exception).hasMessage(message);
                    assertNoSensitiveFailureEvidence(exception, sensitiveValues);
                });
    }

    private void assertNoSensitiveFailureEvidence(
            Throwable exception,
            String... sensitiveValues
    ) {
        StringBuilder causeChain = new StringBuilder();
        Throwable current = exception;
        while (current != null) {
            causeChain.append(current.getClass().getName())
                    .append(':')
                    .append(current.getMessage())
                    .append('\n');
            current = current.getCause();
        }
        StringWriter stackTrace = new StringWriter();
        exception.printStackTrace(new PrintWriter(stackTrace));
        String failureEvidence = causeChain + stackTrace.toString();

        for (String value : sensitiveValues) {
            assertThat(failureEvidence).doesNotContain(value);
        }
    }

    private ChatGenerationRequest validRequest() {
        return request("system prompt", "question text", List.of("context"),
                RESPONSE_SCHEMA, "req-1");
    }

    private ChatGenerationRequest request(
            String systemPrompt,
            String question,
            List<String> contextBlocks,
            String responseSchema,
            String requestId
    ) {
        return new ChatGenerationRequest(
                systemPrompt, question, contextBlocks, responseSchema, requestId);
    }

    private ChatGenerationGateway gateway(RagAiProperties properties) {
        return gateway(properties, Duration.ofSeconds(2));
    }

    private ChatGenerationGateway gateway(RagAiProperties properties, Duration timeout) {
        return new OpenAiCompatibleChatGenerationGateway(
                properties, objectMapper, HttpClient.newHttpClient(), timeout);
    }

    private RagAiProperties properties(String baseUrl, String model, String apiKey) {
        RagAiProperties properties = new RagAiProperties();
        RagAiProperties.ModelEndpoint chat = new RagAiProperties.ModelEndpoint();
        chat.setBaseUrl(baseUrl);
        chat.setModel(model);
        chat.setApiKey(apiKey);
        properties.setChat(chat);
        return properties;
    }

    private void startServer(int status, String body) throws IOException {
        startServer(exchange -> respond(exchange, status, body));
    }

    private void startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] requestBody = exchange.getRequestBody().readAllBytes();
        capturedRequest.set(new CapturedRequest(
                exchange.getRequestURI().getPath(),
                exchange.getRequestMethod(),
                new String(requestBody, StandardCharsets.UTF_8),
                exchange.getRequestHeaders().getFirst("X-Request-Id"),
                exchange.getRequestHeaders().getFirst("Authorization")));
        byte[] responseBody = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, responseBody.length);
        exchange.getResponseBody().write(responseBody);
        exchange.close();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private String successResponse() {
        return """
                {
                  "model": "chat-model",
                  "choices": [
                    {
                      "finish_reason": "stop",
                      "message": {"content": "{\\"conclusion_summary\\":\\"answer\\"}"}
                    }
                  ],
                  "usage": {"prompt_tokens": 4, "completion_tokens": 2}
                }
                """;
    }

    private record CapturedRequest(
            String path,
            String method,
            String body,
            String requestId,
            String authorization
    ) {
    }

    private static final class FailingIOExceptionHttpClient extends StubHttpClient {
        @Override
        public <T> java.net.http.HttpResponse<T> send(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler
        ) throws IOException {
            throw new IOException("simulated-io-secret");
        }
    }

    private abstract static class StubHttpClient extends HttpClient {
        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler
        ) { throw new UnsupportedOperationException(); }
        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler,
                java.net.http.HttpResponse.PushPromiseHandler<T> pushPromiseHandler
        ) { throw new UnsupportedOperationException(); }
        @Override public java.util.Optional<java.net.CookieHandler> cookieHandler() { return java.util.Optional.empty(); }
        @Override public java.util.Optional<Duration> connectTimeout() { return java.util.Optional.empty(); }
        @Override public Redirect followRedirects() { return Redirect.NEVER; }
        @Override public java.util.Optional<java.net.ProxySelector> proxy() { return java.util.Optional.empty(); }
        @Override public javax.net.ssl.SSLContext sslContext() { return null; }
        @Override public javax.net.ssl.SSLParameters sslParameters() { return new javax.net.ssl.SSLParameters(); }
        @Override public java.util.Optional<java.net.Authenticator> authenticator() { return java.util.Optional.empty(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public java.util.Optional<java.util.concurrent.Executor> executor() { return java.util.Optional.of(Runnable::run); }
    }
    private static final class InterruptingHttpClient extends HttpClient {
        @Override
        public <T> java.net.http.HttpResponse<T> send(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler
        ) throws InterruptedException {
            throw new InterruptedException("simulated sensitive interrupt");
        }

        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<T>> sendAsync(
                java.net.http.HttpRequest request,
                java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler,
                java.net.http.HttpResponse.PushPromiseHandler<T> pushPromiseHandler
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.Optional<java.net.CookieHandler> cookieHandler() {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<Duration> connectTimeout() {
            return java.util.Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public java.util.Optional<java.net.ProxySelector> proxy() {
            return java.util.Optional.empty();
        }

        @Override
        public javax.net.ssl.SSLContext sslContext() {
            return null;
        }

        @Override
        public javax.net.ssl.SSLParameters sslParameters() {
            return new javax.net.ssl.SSLParameters();
        }

        @Override
        public java.util.Optional<java.net.Authenticator> authenticator() {
            return java.util.Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public java.util.Optional<java.util.concurrent.Executor> executor() {
            return java.util.Optional.of(Runnable::run);
        }
    }
}
