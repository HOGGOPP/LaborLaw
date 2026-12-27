package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.rag.retrieval.RetrievalCandidateGateway.checkBudget;

@Component
public class ElasticsearchRetrievalCandidateGateway
        implements RetrievalCandidateGateway {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final Duration MIN_RETRY_REMAINING = Duration.ofMillis(200);
    private static final int MAX_ATTEMPTS_WITH_BUDGET = 2;
    private static final Set<Integer> TRANSIENT_HTTP_STATUSES = Set.of(408, 429, 502, 503, 504);
    private static final Set<String> NON_RETRYABLE_ERROR_TYPES = Set.of(
            "mapper_parsing_exception",
            "strict_dynamic_mapping_exception",
            "parsing_exception",
            "illegal_argument_exception",
            "index_not_found_exception",
            "query_shard_exception",
            "search_context_missing_exception",
            "security_exception");
    private static final int MAX_ERROR_CAUSE_DEPTH = 5;
    private static final Pattern INDEX_NAME_PATTERN =
            Pattern.compile("^[a-z0-9][a-z0-9._-]{0,127}$");
    private static final List<String> REQUIRED_TEXT_FIELDS = List.of(
            "document_status",
            "jurisdiction_code",
            "source_title",
            "source_label",
            "content");

    private static final int DENSE_VECTOR_MAX_DIMENSION = 2048;
    private final RagAiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final LexicalQueryBuilder lexicalQueryBuilder;

    public ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(properties, objectMapper, new AgentProperties(), new RetrievalProperties());
    }

    @Autowired
    public ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            AgentProperties agent,
            RetrievalProperties retrieval
    ) {
        this(properties, objectMapper, agent, retrieval,
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this(properties, objectMapper, new AgentProperties(), new RetrievalProperties(), httpClient);
    }

    ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            AgentProperties agent,
            RetrievalProperties retrieval,
            HttpClient httpClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.lexicalQueryBuilder = new LexicalQueryBuilder(agent);
    }

    public List<RetrievalCandidate> search(List<Double> vector, int candidateLimit) {
        return search(vector, new SearchSpec(candidateLimit, null, 0));
    }

    @Override
    public List<RetrievalCandidate> search(List<Double> vector, SearchSpec spec) {
        return search(vector, spec, null);
    }

    @Override
    public List<RetrievalCandidate> search(List<Double> vector, SearchSpec spec, RequestBudget budget) {
        checkBudget(budget);
        int candidateLimit = spec.limit();
        int expected = contentVectorDimension();
        URI target = searchUri(spec.hybrid());
        if (!EmbeddingVectorValidator.hasExpectedDimension(vector, expected)) {
            throw new RagRetrievalException(
                    "EMBEDDING_DIMENSION_MISMATCH",
                    "embedding dimension does not match the index dimension");
        }
        if (!EmbeddingVectorValidator.hasOnlyFiniteValues(vector)) {
            throw new RagRetrievalException(
                    "EMBEDDING_INVALID_VALUE",
                    "embedding contains a non-finite value");
        }

        Map<String, Object> publishedFilter = Map.of(
                "term", Map.of("document_status", "PUBLISHED"));

        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "content_vector");
        knn.put("query_vector", vector);
        knn.put("k", candidateLimit);
        knn.put("num_candidates", Math.min(100, candidateLimit * 2));
        knn.put("filter", publishedFilter);
        Map<String, Object> body = Map.of(
                "size", candidateLimit,
                "knn", knn,
                "_source", List.of(
                        "chunk_ref_id", "document_version_id", "document_status",
                        "jurisdiction_code", "source_title", "source_label",
                        "section", "article_no", "source_url", "content",
                        "authority_level", "effective_from", "effective_to"));
        String payload;
        try {
            payload = objectMapper.writeValueAsString(body);
            if (spec.hybrid()) {
                Map<String, Object> lexicalQuery = Map.of(
                        "bool", Map.of(
                                "must", lexicalQueryBuilder.build(spec.keywords()),
                                "filter", List.of(publishedFilter)));
                Map<String, Object> lexical = Map.of(
                        "size", candidateLimit, "_source", body.get("_source"),
                        "query", lexicalQuery);
                // Independent rankings in one ES request. NDJSON requires a trailing newline.
                payload = "{}\n" + payload + "\n{}\n" + objectMapper.writeValueAsString(lexical) + "\n";
            }
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RagRetrievalException(
                    "SEARCH_UNAVAILABLE", "search service is unavailable", ex);
        }

        int maxAttempts = budget == null ? 1 : MAX_ATTEMPTS_WITH_BUDGET;
        for (int attempt = 1; ; attempt++) {
            boolean canRetry = attempt < maxAttempts;
            Duration requestTimeout = attemptTimeout(budget);
            HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                    .timeout(requestTimeout)
                    .header("Content-Type", spec.hybrid() ? "application/x-ndjson" : "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            addBasicAuth(builder);
            HttpResponse<String> response;
            try {
                response = sendAttempt(builder.build(), requestTimeout);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new RagRetrievalException(
                        budget == null ? "SEARCH_UNAVAILABLE" : "SEARCH_CANCELLED",
                        "search request was interrupted", ex);
            } catch (CancellationException ex) {
                throw new RagRetrievalException(
                        budget == null ? "SEARCH_UNAVAILABLE" : "SEARCH_CANCELLED",
                        "search request was cancelled", ex);
            } catch (TimeoutException ex) {
                if (canRetry && hasRetryBudget(budget)) {
                    continue;
                }
                throw timeoutOrUnavailable(budget, ex);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw new RagRetrievalException(
                            budget == null ? "SEARCH_UNAVAILABLE" : "SEARCH_CANCELLED",
                            "search request was interrupted", cause);
                }
                if (cause instanceof CancellationException) {
                    throw new RagRetrievalException(
                            budget == null ? "SEARCH_UNAVAILABLE" : "SEARCH_CANCELLED",
                            "search request was cancelled", cause);
                }
                if (cause instanceof HttpTimeoutException) {
                    if (canRetry && hasRetryBudget(budget)) {
                        continue;
                    }
                    throw timeoutOrUnavailable(budget, cause);
                }
                if (cause instanceof IOException) {
                    if (canRetry && hasRetryBudget(budget)) {
                        continue;
                    }
                    throw new RagRetrievalException(
                            "SEARCH_UNAVAILABLE", "search service is unavailable", cause);
                }
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is unavailable", cause == null ? ex : cause);
            } catch (Exception ex) {
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is unavailable", ex);
            }

            checkBudget(budget);
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                throw new RagRetrievalException(
                        "SEARCH_CONFIGURATION_ERROR",
                        "search authentication is not configured correctly");
            }
            if (TRANSIENT_HTTP_STATUSES.contains(status)) {
                if (isNonRetryableErrorBody(response.body())) {
                    throw new RagRetrievalException(
                            "SEARCH_PROTOCOL_ERROR",
                            "search request is incompatible with the configured index");
                }
                if (canRetry && hasRetryBudget(budget)) {
                    continue;
                }
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is temporarily unavailable");
            }
            if (status >= 400 && status < 500) {
                throw new RagRetrievalException(
                        "SEARCH_PROTOCOL_ERROR",
                        "search request is incompatible with the configured index");
            }
            if (status < 200 || status >= 300) {
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is unavailable");
            }
            return parseResponse(response.body(), spec);
        }
    }

    private HttpResponse<String> sendAttempt(HttpRequest request, Duration timeout)
            throws InterruptedException, TimeoutException, ExecutionException {
        CompletableFuture<HttpResponse<String>> future = httpClient.sendAsync(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException | InterruptedException ex) {
            future.cancel(true);
            throw ex;
        }
    }

    private Duration attemptTimeout(RequestBudget budget) {
        if (budget == null) {
            return TIMEOUT;
        }
        checkBudget(budget);
        Duration capped = budget.cap(TIMEOUT);
        if (capped.toMillis() == 0) {
            throw new RagRetrievalException("SEARCH_TIMEOUT", "retrieval request budget exhausted");
        }
        return capped;
    }

    private boolean hasRetryBudget(RequestBudget budget) {
        return budget != null
                && !Thread.currentThread().isInterrupted()
                && budget.remaining().compareTo(MIN_RETRY_REMAINING) >= 0;
    }

    private RagRetrievalException timeoutOrUnavailable(RequestBudget budget, Throwable cause) {
        if (budget != null && budget.remainingMillis() == 0) {
            return new RagRetrievalException("SEARCH_TIMEOUT", "retrieval request budget exhausted", cause);
        }
        return new RagRetrievalException("SEARCH_UNAVAILABLE", "search service timed out", cause);
    }

    private boolean isNonRetryableErrorBody(String body) {
        if (!StringUtils.hasText(body)) {
            return false;
        }
        try {
            JsonNode error = objectMapper.readTree(body).path("error");
            if (error.isMissingNode() || error.isNull()) {
                return false;
            }
            if (isNonRetryableErrorNode(error, 0)) {
                return true;
            }
            JsonNode causes = error.path("root_cause");
            if (causes.isArray()) {
                for (JsonNode cause : causes) {
                    if (isNonRetryableErrorNode(cause, 0)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean isNonRetryableErrorNode(JsonNode node, int depth) {
        if (node == null || node.isMissingNode() || node.isNull() || depth > MAX_ERROR_CAUSE_DEPTH) {
            return false;
        }
        String type = node.path("type").asText("").toLowerCase(Locale.ROOT);
        if (NON_RETRYABLE_ERROR_TYPES.contains(type)
                || type.contains("mapper")
                || type.contains("mapping")
                || type.contains("parsing_exception")) {
            return true;
        }
        return isNonRetryableErrorNode(node.path("caused_by"), depth + 1);
    }

    private List<RetrievalCandidate> parseResponse(String json, SearchSpec spec) {
        try {
            JsonNode root = objectMapper.readTree(json);
            if (!spec.hybrid()) return parseCandidates(root);
            validateResponse(root);
            JsonNode responses = root.path("responses");
            if (!responses.isArray() || responses.size() != 2) throw protocolError();
            List<RetrievalCandidate> vectors = parseCandidates(responses.get(0)).stream()
                    .filter(hit -> hit.score() >= spec.vectorMinScore()).toList();
            List<RetrievalCandidate> keywords = parseCandidates(responses.get(1));
            // Validate both responses, but require a semantic match before admitting lexical hits.
            if (vectors.isEmpty()) return List.of();
            return ReciprocalRankFusion.fuse(vectors, keywords);
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (Exception ex) {
            throw protocolError();
        }
    }

    private void validateResponse(JsonNode response) {
        int status = response.path("status").asInt(200);
        if (response.path("timed_out").asBoolean() || response.path("_shards").path("failed").asInt() > 0
                || status == 408 || status == 429 || status >= 500) {
            throw new RagRetrievalException("SEARCH_UNAVAILABLE", "search service is unavailable");
        }
        if (status == 401 || status == 403) throw configurationError("search authentication failed");
        if (response.has("error") || status != 200) throw protocolError();
    }

    private List<RetrievalCandidate> parseCandidates(JsonNode response) {
        validateResponse(response);
        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isArray()) {
            throw protocolError();
        }
        List<RetrievalCandidate> result = new ArrayList<>();
        for (JsonNode hit : hits) {
            JsonNode source = hit.path("_source");
            validateHit(hit, source);
            result.add(new RetrievalCandidate(
                    source.path("chunk_ref_id").longValue(),
                    source.path("document_version_id").longValue(),
                    hit.path("_score").doubleValue(),
                    text(source, "source_title"),
                    text(source, "source_label"),
                    text(source, "section"),
                    text(source, "article_no"),
                    text(source, "source_url"),
                    text(source, "content"),
                    source.path("authority_level").intValue(),
                    date(source, "effective_from"),
                    date(source, "effective_to"),
                    text(source, "document_status"),
                    text(source, "jurisdiction_code")));
        }
        return List.copyOf(result);
    }

    private void validateHit(JsonNode hit, JsonNode source) {
        if (!source.isObject()
                || !isLong(source.path("chunk_ref_id"))
                || !isLong(source.path("document_version_id"))
                || !hit.path("_score").isNumber()
                || !source.path("authority_level").isInt()) {
            throw protocolError();
        }
        for (String field : REQUIRED_TEXT_FIELDS) {
            if (!source.path(field).isTextual()) {
                throw protocolError();
            }
        }
    }

    private boolean isLong(JsonNode node) {
        return node.isIntegralNumber()
                && node.canConvertToLong()
                && node.longValue() > 0;
    }

    private int contentVectorDimension() {
        RagAiProperties.ModelEndpoint embedding =
                properties == null ? null : properties.getEmbedding();
        Integer configured = embedding == null ? null : embedding.getDimension();
        if (configured == null || configured <= 0) {
            return DENSE_VECTOR_MAX_DIMENSION;
        }
        return Math.min(configured, DENSE_VECTOR_MAX_DIMENSION);
    }


    private URI searchUri(boolean hybrid) {
        RagAiProperties.Elasticsearch es = properties.getElasticsearch();
        if (es == null || !StringUtils.hasText(es.getUrl())) {
            throw configurationError("search endpoint is not configured");
        }
        if (!StringUtils.hasText(es.getKnowledgeIndex())
                || !INDEX_NAME_PATTERN.matcher(es.getKnowledgeIndex()).matches()) {
            throw configurationError("search index is not configured correctly");
        }
        try {
            URI baseUri = URI.create(es.getUrl().trim());
            String scheme = baseUri.getScheme();
            if (!baseUri.isAbsolute()
                    || !("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    || !StringUtils.hasText(baseUri.getHost())
                    || baseUri.getPort() == 0
                    || baseUri.getPort() > 65535
                    || baseUri.getUserInfo() != null
                    || baseUri.getQuery() != null
                    || baseUri.getFragment() != null) {
                throw configurationError(
                        "search endpoint is not configured correctly");
            }
            String base = baseUri.toString().replaceAll("/+$", "");
            return URI.create(base + "/" + es.getKnowledgeIndex() + (hybrid ? "/_msearch" : "/_search"));
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (IllegalArgumentException ex) {
            throw configurationError(
                    "search endpoint is not configured correctly");
        }
    }

    private RagRetrievalException configurationError(String message) {
        return new RagRetrievalException(
                "SEARCH_CONFIGURATION_ERROR", message);
    }

    private void addBasicAuth(HttpRequest.Builder builder) {
        RagAiProperties.Elasticsearch es = properties.getElasticsearch();
        if (es == null
                || !StringUtils.hasText(es.getUsername())
                || !StringUtils.hasText(es.getPassword())) {
            return;
        }
        String raw = es.getUsername().trim() + ":" + es.getPassword().trim();
        builder.header("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
    }

    private String text(JsonNode source, String field) {
        JsonNode node = source.path(field);
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    private LocalDate date(JsonNode source, String field) {
        String value = text(source, field);
        return value == null || value.isBlank() ? null : LocalDate.parse(value);
    }

    private RagRetrievalException protocolError() {
        return new RagRetrievalException(
                "SEARCH_PROTOCOL_ERROR", "search response is incompatible");
    }
}
