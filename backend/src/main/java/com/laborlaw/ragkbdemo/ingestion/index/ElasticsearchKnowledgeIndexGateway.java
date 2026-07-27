package com.laborlaw.ragkbdemo.ingestion.index;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class ElasticsearchKnowledgeIndexGateway implements KnowledgeIndexGateway {
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final int DENSE_VECTOR_MAX_DIMENSION = 2048;
    private static final String RESOURCE_ALREADY_EXISTS =
            "resource_already_exists_exception";
    private static final Pattern INDEX_NAME_PATTERN =
            Pattern.compile("^[a-z0-9][a-z0-9._-]{0,127}$");

    private final RagAiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public ElasticsearchKnowledgeIndexGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(properties, objectMapper,
                HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    ElasticsearchKnowledgeIndexGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public void initialize() {
        URI uri = indexUri();
        HttpRequest.Builder head = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .method("HEAD", HttpRequest.BodyPublishers.noBody());
        addBasicAuth(head);
        int status = send(head.build());
        if (isSuccessful(status)) {
            return;
        }
        if (status != 404) {
            throwForStatus(status);
        }
        createIndex(uri);
    }

    @Override
    public void stage(List<KnowledgeIndexDocument> documents) {
        if (documents == null) {
            throw new IllegalArgumentException("documents must not be null");
        }
        for (KnowledgeIndexDocument document : documents) {
            if (document == null || !"INGESTING".equals(document.documentStatus())) {
                throw new IllegalArgumentException(
                        "staged documents must be INGESTING");
            }
            if (!EmbeddingVectorValidator.hasExpectedDimension(
                    document.contentVector(), contentVectorDimension())) {
                throw new IllegalArgumentException(
                        "contentVector dimension must match the index dimension");
            }
            if (!EmbeddingVectorValidator.hasOnlyFiniteValues(document.contentVector())) {
                throw new IllegalArgumentException(
                        "contentVector values must be finite numbers");
            }
        }
        for (KnowledgeIndexDocument document : documents) {
            mutate("PUT", documentUri(document.esDocumentId()),
                    documentBody(document), false);
        }
    }

    @Override
    public void activate(List<String> documentIds) {
        updateStatus(documentIds, "PUBLISHED");
    }

    @Override
    public void supersede(List<String> documentIds) {
        updateStatus(documentIds, "SUPERSEDED");
    }

    @Override
    public void delete(List<String> documentIds) {
        for (String id : validatedDocumentIds(documentIds)) {
            mutate("DELETE", documentUri(id), null, true);
        }
    }

    private void updateStatus(List<String> documentIds, String status) {
        String body = writeJson(Map.of(
                "doc", Map.of("document_status", status)));
        for (String id : validatedDocumentIds(documentIds)) {
            mutate("POST", updateUri(id), body, false);
        }
    }

    private List<String> validatedDocumentIds(List<String> documentIds) {
        if (documentIds == null) {
            throw new IllegalArgumentException("documentIds must not be null");
        }
        if (documentIds.stream().anyMatch(id -> id == null || id.isBlank())) {
            throw new IllegalArgumentException("documentIds must not contain blanks");
        }
        return List.copyOf(documentIds);
    }

    private void createIndex(URI uri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(
                        createIndexBody(), StandardCharsets.UTF_8));
        addBasicAuth(builder);
        HttpResponse<String> response = sendWithBody(builder.build());
        int status = response.statusCode();
        if (isSuccessful(status)) {
            return;
        }
        String body = response.body();
        if ((status == 400 || status == 409)
                && body != null
                && body.contains(RESOURCE_ALREADY_EXISTS)) {
            return;
        }
        throwForStatus(status);
    }

    private HttpResponse<String> sendWithBody(HttpRequest request) {
        try {
            return httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        }
    }

    private void mutate(
            String method,
            URI uri,
            String body,
            boolean tolerateNotFound
    ) {
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(
                        body, StandardCharsets.UTF_8);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .method(method, publisher);
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        addBasicAuth(builder);
        int status = send(builder.build());
        if (isSuccessful(status) || (tolerateNotFound && status == 404)) {
            return;
        }
        throwForStatus(status);
    }

    private int send(HttpRequest request) {
        try {
            return httpClient.send(
                    request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        }
    }

    private void throwForStatus(int status) {
        if (status == 401 || status == 403) {
            throw new KnowledgeIndexException(
                    "INDEX_CONFIGURATION_ERROR",
                    "formal index authentication is not configured correctly");
        }
        if (status == 408 || status == 429 || status >= 500) {
            throw unavailable();
        }
        throw new KnowledgeIndexException(
                "INDEX_PROTOCOL_ERROR",
                "formal index request is incompatible with the configured index");
    }

    private KnowledgeIndexException unavailable() {
        return new KnowledgeIndexException(
                "INDEX_UNAVAILABLE",
                "formal index service is temporarily unavailable");
    }

    private boolean isSuccessful(int status) {
        return status >= 200 && status < 300;
    }

    private URI indexUri() {
        return URI.create(validatedBaseUrl() + "/" + validatedIndexName());
    }

    private URI documentUri(String id) {
        return URI.create(indexUri() + "/_doc/" + encode(id));
    }

    private URI updateUri(String id) {
        return URI.create(indexUri() + "/_update/" + encode(id));
    }

    private String validatedBaseUrl() {
        RagAiProperties.Elasticsearch elasticsearch =
                properties == null ? null : properties.getElasticsearch();
        if (elasticsearch == null
                || elasticsearch.getUrl() == null
                || elasticsearch.getUrl().isBlank()) {
            throw configurationError();
        }
        try {
            URI uri = URI.create(elasticsearch.getUrl().trim());
            String scheme = uri.getScheme();
            if (!uri.isAbsolute()
                    || !("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getHost().isBlank()
                    || uri.getPort() == 0
                    || uri.getPort() > 65535
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw configurationError();
            }
            return uri.toString().replaceAll("/+$", "");
        } catch (KnowledgeIndexException ex) {
            throw ex;
        } catch (IllegalArgumentException ex) {
            throw configurationError();
        }
    }

    private String validatedIndexName() {
        RagAiProperties.Elasticsearch elasticsearch =
                properties == null ? null : properties.getElasticsearch();
        String index = elasticsearch == null
                ? null : elasticsearch.getKnowledgeIndex();
        if (index == null || !INDEX_NAME_PATTERN.matcher(index).matches()) {
            throw configurationError();
        }
        return index;
    }

    private KnowledgeIndexException configurationError() {
        return new KnowledgeIndexException(
                "INDEX_CONFIGURATION_ERROR",
                "formal index endpoint is not configured correctly");
    }

    private String createIndexBody() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("chunk_ref_id", Map.of("type", "long"));
        fields.put("document_version_id", Map.of("type", "long"));
        fields.put("ingestion_job_id", Map.of("type", "long"));
        fields.put("document_status", Map.of("type", "keyword"));
        fields.put("jurisdiction_code", Map.of("type", "keyword"));
        fields.put("source_title", textWithKeyword());
        fields.put("source_label", Map.of("type", "keyword"));
        fields.put("section", textWithKeyword());
        fields.put("article_no", Map.of("type", "keyword"));
        fields.put("source_url", Map.of("type", "keyword"));
        fields.put("content", Map.of("type", "text"));
        fields.put("content_vector", denseVectorField());
        fields.put("authority_level", Map.of("type", "integer"));
        fields.put("effective_from", dateField());
        fields.put("effective_to", dateField());
        return writeJson(Map.of("mappings", Map.of("properties", fields)));
    }

    private String documentBody(KnowledgeIndexDocument document) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chunk_ref_id", document.chunkRefId());
        payload.put("document_version_id", document.documentVersionId());
        payload.put("ingestion_job_id", document.ingestionJobId());
        payload.put("document_status", document.documentStatus());
        payload.put("jurisdiction_code", document.jurisdictionCode());
        payload.put("source_title", document.sourceTitle());
        payload.put("source_label", document.sourceLabel());
        payload.put("section", document.section());
        payload.put("article_no", document.articleNo());
        payload.put("source_url", document.sourceUrl());
        payload.put("content", document.content());
        payload.put("content_vector", document.contentVector());
        payload.put("authority_level", document.authorityLevel());
        payload.put("effective_from", dateValue(document.effectiveFrom()));
        payload.put("effective_to", dateValue(document.effectiveTo()));
        return writeJson(payload);
    }

    private String dateValue(LocalDate value) {
        return value == null ? null : value.toString();
    }

    private Map<String, Object> denseVectorField() {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "dense_vector");
        field.put("dims", contentVectorDimension());
        field.put("index", true);
        field.put("similarity", "cosine");
        return field;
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

    private Map<String, Object> textWithKeyword() {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "text");
        field.put("fields", Map.of("keyword", Map.of(
                "type", "keyword",
                "ignore_above", 256)));
        return field;
    }

    private Map<String, Object> dateField() {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "date");
        field.put("format", "strict_date_optional_time||epoch_millis");
        return field;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException | RuntimeException ex) {
            throw new KnowledgeIndexException(
                    "INDEX_PROTOCOL_ERROR",
                    "formal index request could not be encoded");
        }
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private void addBasicAuth(HttpRequest.Builder builder) {
        RagAiProperties.Elasticsearch elasticsearch =
                properties == null ? null : properties.getElasticsearch();
        if (elasticsearch == null
                || elasticsearch.getUsername() == null
                || elasticsearch.getUsername().isBlank()
                || elasticsearch.getPassword() == null
                || elasticsearch.getPassword().isBlank()) {
            return;
        }
        String raw = elasticsearch.getUsername().trim()
                + ":" + elasticsearch.getPassword().trim();
        builder.header("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
    }
}
