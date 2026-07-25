package com.laborlaw.ragkbdemo.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class FormalKnowledgeIndexHttpFixture implements AutoCloseable {
    private final ObjectMapper objectMapper;
    private final HttpServer server;
    private final ConcurrentHashMap<String, JsonNode> documents =
            new ConcurrentHashMap<>();
    private volatile JsonNode mapping;
    private volatile boolean indexExists;

    private FormalKnowledgeIndexHttpFixture(ObjectMapper objectMapper)
            throws IOException {
        this.objectMapper = objectMapper;
        this.mapping = objectMapper.createObjectNode();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
    }

    public static FormalKnowledgeIndexHttpFixture start(ObjectMapper mapper)
            throws IOException {
        FormalKnowledgeIndexHttpFixture fixture =
                new FormalKnowledgeIndexHttpFixture(mapper);
        fixture.server.start();
        return fixture;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public Set<String> mappingFields() {
        Set<String> names = new LinkedHashSet<>();
        mapping.fieldNames().forEachRemaining(names::add);
        return Set.copyOf(names);
    }

    public JsonNode storedDocument(String id) {
        JsonNode value = documents.get(id);
        return value == null ? null : value.deepCopy();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            String[] segments = exchange.getRequestURI().getPath()
                    .substring(1).split("/");
            String method = exchange.getRequestMethod();
            if (segments.length == 1 && !segments[0].isBlank()) {
                handleIndex(exchange, method);
            } else if (segments.length == 3 && "_doc".equals(segments[1])) {
                handleDocument(exchange, method, decode(segments[2]));
            } else if (segments.length == 3 && "_update".equals(segments[1])) {
                handleUpdate(exchange, method, decode(segments[2]));
            } else if (segments.length == 2 && "_search".equals(segments[1])) {
                handleSearch(exchange, method);
            } else {
                respond(exchange, 404, objectMapper.createObjectNode());
            }
        } catch (Exception ex) {
            respond(exchange, 400, objectMapper.createObjectNode());
        } finally {
            exchange.close();
        }
    }

    private void handleIndex(HttpExchange exchange, String method)
            throws IOException {
        if ("HEAD".equals(method)) {
            respond(exchange, indexExists ? 200 : 404, null);
            return;
        }
        if (!"PUT".equals(method)) {
            respond(exchange, 405, objectMapper.createObjectNode());
            return;
        }
        JsonNode request = readJson(exchange);
        JsonNode properties = request.path("mappings").path("properties");
        if (!properties.isObject()) {
            respond(exchange, 400, objectMapper.createObjectNode());
            return;
        }
        mapping = properties.deepCopy();
        indexExists = true;
        respond(exchange, 201, objectMapper.createObjectNode());
    }

    private void handleDocument(HttpExchange exchange, String method, String id)
            throws IOException {
        if (!"PUT".equals(method) || !indexExists) {
            respond(exchange, 404, objectMapper.createObjectNode());
            return;
        }
        JsonNode document = readJson(exchange);
        if (!document.isObject()) {
            respond(exchange, 400, objectMapper.createObjectNode());
            return;
        }
        documents.put(id, document.deepCopy());
        respond(exchange, 201, objectMapper.createObjectNode());
    }

    private void handleUpdate(HttpExchange exchange, String method, String id)
            throws IOException {
        if (!"POST".equals(method) || !indexExists) {
            respond(exchange, 404, objectMapper.createObjectNode());
            return;
        }
        JsonNode update = readJson(exchange).path("doc");
        if (!update.isObject() || !documents.containsKey(id)) {
            respond(exchange, 404, objectMapper.createObjectNode());
            return;
        }
        documents.computeIfPresent(id, (key, existing) -> {
            ObjectNode merged = ((ObjectNode) existing).deepCopy();
            update.fields().forEachRemaining(field ->
                    merged.set(field.getKey(), field.getValue()));
            return merged;
        });
        respond(exchange, 200, objectMapper.createObjectNode());
    }

    private void handleSearch(HttpExchange exchange, String method)
            throws IOException {
        if (!"POST".equals(method) || !indexExists) {
            respond(exchange, 404, objectMapper.createObjectNode());
            return;
        }
        JsonNode queryVector = readJson(exchange).path("knn").path("query_vector");
        if (!queryVector.isArray()) {
            respond(exchange, 400, objectMapper.createObjectNode());
            return;
        }
        ArrayNode hits = objectMapper.createArrayNode();
        AtomicInteger scoreOrder = new AtomicInteger();
        documents.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.naturalOrder()))
                .forEach(entry -> {
                    ObjectNode hit = hits.addObject();
                    hit.put("_score", 1.0 - scoreOrder.getAndIncrement() * 0.01);
                    hit.set("_source", entry.getValue().deepCopy());
                });
        ObjectNode response = objectMapper.createObjectNode();
        response.putObject("hits").set("hits", hits);
        respond(exchange, 200, response);
    }

    private JsonNode readJson(HttpExchange exchange) throws IOException {
        return objectMapper.readTree(exchange.getRequestBody().readAllBytes());
    }

    private String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private void respond(HttpExchange exchange, int status, JsonNode body)
            throws IOException {
        if ("HEAD".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        byte[] bytes = body == null ? new byte[0]
                : objectMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
