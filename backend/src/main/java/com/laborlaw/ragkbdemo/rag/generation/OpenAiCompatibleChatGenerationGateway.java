package com.laborlaw.ragkbdemo.rag.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.ProtocolException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

@Component
public class OpenAiCompatibleChatGenerationGateway implements ChatGenerationGateway {

    private static final Logger LOG = LoggerFactory.getLogger(OpenAiCompatibleChatGenerationGateway.class);
    private static final long[] BACKOFF_MS = {500, 1500};
    // Reserve time for retrieval and persistence inside the frontend's 240 s deadline.
    private static final Duration TOTAL_BUDGET = Duration.ofSeconds(195);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(3);
    private static final String CONFIGURATION_ERROR = "CHAT_CONFIGURATION_ERROR";
    private static final String TIMEOUT_ERROR = "CHAT_TIMEOUT";
    private static final String EMPTY_RESPONSE_ERROR = "CHAT_EMPTY_RESPONSE";
    private static final String PROTOCOL_ERROR = "CHAT_PROTOCOL_ERROR";

    private final RagAiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Duration timeout;

    @Autowired
    public OpenAiCompatibleChatGenerationGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper
    ) {
        this(
                properties,
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .build(),
                DEFAULT_TIMEOUT);
    }

    OpenAiCompatibleChatGenerationGateway(
            RagAiProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            Duration timeout
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.timeout = timeout;
    }

    @Override
    public ChatGenerationResponse generate(ChatGenerationRequest request) {
        return generate(request, RequestBudget.start(TOTAL_BUDGET));
    }

    @Override
    public ChatGenerationResponse generate(ChatGenerationRequest request, RequestBudget budget) {
        RagAiProperties.ModelEndpoint chat = properties.getChat();
        if (chat == null
                || !StringUtils.hasText(chat.getBaseUrl())
                || !StringUtils.hasText(chat.getModel())) {
            throw new ChatGenerationException(
                    CONFIGURATION_ERROR, "chat endpoint is not configured");
        }

        URI endpoint = endpoint(chat.getBaseUrl());
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .header("X-Request-Id", request.requestId())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            buildBody(chat, request), StandardCharsets.UTF_8));
            if (StringUtils.hasText(chat.getApiKey())) {
                builder.header("Authorization", "Bearer " + chat.getApiKey().trim());
            }

            HttpResponse<String> response = GenerationBudgetPolicy.send(httpClient, builder, budget, timeout, BACKOFF_MS);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String diagnostic = statusDiagnostic(response.statusCode());
                LOG.warn("chat httpStatus={} diagnostic={}", response.statusCode(), diagnostic);
                throw new ChatGenerationException(
                        diagnostic, "chat service returned a non-success status");
            }
            return parse(response.body());
        } catch (ChatGenerationException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            LOG.warn("chat diagnostic=CHAT_TIMEOUT");
            throw new ChatGenerationException(
                    TIMEOUT_ERROR, "chat service timed out");
        } catch (JsonProcessingException | ProtocolException ex) {
            throw protocolError();
        } catch (IOException ex) {
            LOG.warn("chat diagnostic=CHAT_UNAVAILABLE type={}", ex.getClass().getSimpleName());
            throw new ChatGenerationException("CHAT_UNAVAILABLE", "chat service is unavailable");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ChatGenerationException(
                    TIMEOUT_ERROR, "chat request was interrupted");
        } catch (RuntimeException ignored) {
            throw protocolError();
        }
    }

    private String buildBody(
            RagAiProperties.ModelEndpoint chat,
            ChatGenerationRequest request
    ) throws JsonProcessingException {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", chat.getModel().trim());
        root.put("stream", false);

        ArrayNode messages = root.putArray("messages");
        ObjectNode systemMessage = messages.addObject()
                .put("role", "system")
                .put("content", request.systemPrompt());
        messages.addObject()
                .put("role", "user")
                .put("content", String.join("\n\n", request.contextBlocks())
                        + "\n\n用户问题：\n"
                        + request.question());

        if (chat.getStructuredOutputMode()
                == RagAiProperties.StructuredOutputMode.JSON_OBJECT) {
            systemMessage.put("content",
                    request.systemPrompt()
                            + "\n\n\u53ea\u8fd4\u56de\u4e00\u4e2a JSON \u5bf9\u8c61\uff0c\u4e14\u5fc5\u987b\u7b26\u5408\u4ee5\u4e0b JSON Schema\uff1a\n"
                            + request.responseSchema());
            root.putObject("response_format").put("type", "json_object");
        } else {
            ObjectNode responseFormat = root.putObject("response_format");
            responseFormat.put("type", "json_schema");
            ObjectNode jsonSchema = responseFormat.putObject("json_schema");
            jsonSchema.put("name", "legal_answer");
            jsonSchema.put("strict", true);
            jsonSchema.set("schema", objectMapper.readTree(request.responseSchema()));
        }
        return objectMapper.writeValueAsString(root);
    }

    private ChatGenerationResponse parse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                throw protocolError();
            }

            JsonNode choices = root.get("choices");
            if (choices == null || !choices.isArray()) {
                throw protocolError();
            }
            if (choices.isEmpty()) {
                throw new ChatGenerationException(
                        EMPTY_RESPONSE_ERROR, "chat response did not contain a choice");
            }

            JsonNode firstChoice = choices.get(0);
            if (firstChoice == null || !firstChoice.isObject()) {
                throw protocolError();
            }
            JsonNode contentNode = firstChoice.path("message").get("content");
            if (contentNode == null || !contentNode.isTextual()) {
                throw protocolError();
            }
            String content = contentNode.asText();
            if (content.isBlank()) {
                throw new ChatGenerationException(
                        EMPTY_RESPONSE_ERROR, "chat response content was empty");
            }

            JsonNode usage = root.path("usage");
            return new ChatGenerationResponse(
                    content,
                    root.path("model").asText(""),
                    firstChoice.path("finish_reason").asText(""),
                    usage.path("prompt_tokens").asInt(0),
                    usage.path("completion_tokens").asInt(0));
        } catch (ChatGenerationException ex) {
            throw ex;
        } catch (Exception ignored) {
            throw new ChatGenerationException(
                    PROTOCOL_ERROR, "chat response is incompatible");
        }
    }

    private URI endpoint(String configuredBaseUrl) {
        try {
            String baseUrl = configuredBaseUrl.trim().replaceAll("/+$", "");
            URI base = URI.create(baseUrl);
            String scheme = base.getScheme();
            if (!base.isAbsolute()
                    || scheme == null
                    || (!"http".equals(scheme.toLowerCase(Locale.ROOT))
                    && !"https".equals(scheme.toLowerCase(Locale.ROOT)))
                    || !StringUtils.hasText(base.getHost())
                    || base.getUserInfo() != null
                    || base.getRawQuery() != null
                    || base.getRawFragment() != null) {
                throw new IllegalArgumentException("invalid endpoint");
            }
            return URI.create(baseUrl + "/chat/completions");
        } catch (IllegalArgumentException ex) {
            throw new ChatGenerationException(
                    CONFIGURATION_ERROR, "chat endpoint is invalid");
        }
    }

    private String statusDiagnostic(int status) {
        if (status == 429) return "CHAT_RATE_LIMITED";
        if (GenerationBudgetPolicy.isTransientStatus(status)) return "CHAT_UNAVAILABLE";
        return PROTOCOL_ERROR;
    }

    private ChatGenerationException protocolError() {
        return new ChatGenerationException(
                PROTOCOL_ERROR, "chat response is incompatible");
    }
}
