package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class ElasticsearchRetrievalCandidateGateway
        implements RetrievalCandidateGateway {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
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

    @Autowired
    public ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(properties, objectMapper,
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    ElasticsearchRetrievalCandidateGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public List<RetrievalCandidate> search(
            List<Double> vector,
            int candidateLimit
    ) {
        int expected = contentVectorDimension();
        URI target = searchUri();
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

        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "content_vector");
        knn.put("query_vector", vector);
        knn.put("k", candidateLimit);
        knn.put("num_candidates", Math.min(100, candidateLimit * 2));
        Map<String, Object> body = Map.of(
                "size", candidateLimit,
                "knn", knn,
                "_source", List.of(
                        "chunk_ref_id", "document_version_id", "document_status",
                        "jurisdiction_code", "source_title", "source_label",
                        "section", "article_no", "source_url", "content",
                        "authority_level", "effective_from", "effective_to"));
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body),
                            StandardCharsets.UTF_8));
            addBasicAuth(builder);
            HttpResponse<String> response = httpClient.send(
                    builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                throw new RagRetrievalException(
                        "SEARCH_CONFIGURATION_ERROR",
                        "search authentication is not configured correctly");
            }
            if (response.statusCode() == 408 || response.statusCode() == 429) {
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is temporarily unavailable");
            }
            if (response.statusCode() >= 400 && response.statusCode() < 500) {
                throw new RagRetrievalException(
                        "SEARCH_PROTOCOL_ERROR",
                        "search request is incompatible with the configured index");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RagRetrievalException(
                        "SEARCH_UNAVAILABLE", "search service is unavailable");
            }
            return parseCandidates(response.body());
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RagRetrievalException(
                    "SEARCH_UNAVAILABLE", "search request was interrupted", ex);
        } catch (Exception ex) {
            throw new RagRetrievalException(
                    "SEARCH_UNAVAILABLE", "search service is unavailable", ex);
        }
    }

    private List<RetrievalCandidate> parseCandidates(String json) {
        try {
            JsonNode hits = objectMapper.readTree(json).path("hits").path("hits");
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
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new RagRetrievalException(
                    "SEARCH_PROTOCOL_ERROR", "search response is incompatible", ex);
        }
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


    private URI searchUri() {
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
            return URI.create(base + "/" + es.getKnowledgeIndex() + "/_search");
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
