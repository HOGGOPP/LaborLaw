package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Safe JSON codec for {@code qa_answer.agent_trace}.
 * <p>
 * Decoding never throws on null, blank, corrupt, or unsupported-version payloads;
 * it returns {@code null} so history reads stay available and continuation is disabled.
 * Encoding rejects any unexpected sensitive or internal field names before persistence.
 */
@Component
public class AgentTraceCodec {
    private static final String PERSISTENCE_FAILURE = "QA terminal persistence failed";
    private static final Set<String> FORBIDDEN_KEYS = Set.of(
            "params",
            "continuation",
            "sessiontoken",
            "session_token",
            "chunkrefid",
            "chunk_ref_id",
            "documentversionid",
            "document_version_id",
            "question",
            "redactedquestion",
            "redacted_question",
            "prompt",
            "provideroutput",
            "provider_output",
            "errormessage",
            "error_message",
            "internalid",
            "internal_id",
            "sessioninternalid",
            "session_internal_id",
            "answerinternalid",
            "answer_internal_id"
    );

    private final ObjectMapper objectMapper;

    public AgentTraceCodec(ObjectMapper objectMapper) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("objectMapper must not be null");
        }
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public String encode(AgentTrace trace) {
        if (trace == null) {
            return null;
        }
        if (trace.version() != AgentTrace.VERSION) {
            throw new IllegalStateException(PERSISTENCE_FAILURE);
        }
        try {
            JsonNode tree = objectMapper.valueToTree(trace);
            assertNoForbiddenKeys(tree);
            return objectMapper.writeValueAsString(tree);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new IllegalStateException(PERSISTENCE_FAILURE);
        }
    }

    public AgentTrace decode(String persistedJson) {
        if (persistedJson == null || persistedJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(persistedJson);
            if (!hasValidWireShape(root)) {
                return null;
            }
            return objectMapper.treeToValue(root, AgentTrace.class);
        } catch (JsonProcessingException | RuntimeException exception) {
            return null;
        }
    }

    public AgentTrace decodeForAnswer(
            String persistedJson,
            QaAnswerStatus status,
            List<Integer> publicCitationNos) {
        if (status == null) {
            return null;
        }
        AgentTrace trace = decode(persistedJson);
        if (trace == null) {
            return null;
        }
        if (trace.partial() && status != QaAnswerStatus.COMPLETED) {
            return null;
        }
        try {
            trace.validateCitations(publicCitationNos == null ? List.of() : publicCitationNos);
            return trace;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private void assertNoForbiddenKeys(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String normalized = entry.getKey().toLowerCase(Locale.ROOT);
                if (FORBIDDEN_KEYS.contains(normalized)) {
                    throw new IllegalArgumentException("forbidden field in agent trace");
                }
                assertNoForbiddenKeys(entry.getValue());
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                assertNoForbiddenKeys(child);
            }
        }
    }

    private boolean hasValidWireShape(JsonNode root) {
        if (root == null || !root.isObject()) {
            return false;
        }
        JsonNode version = root.get("version");
        if (version == null || !version.isIntegralNumber() || !version.canConvertToInt()
                || version.intValue() != AgentTrace.VERSION) {
            return false;
        }
        JsonNode route = root.get("route");
        JsonNode partial = root.get("partial");
        JsonNode steps = root.get("steps");
        JsonNode items = root.get("items");
        if (route == null || !route.isTextual()
                || partial == null || !partial.isBoolean()
                || steps == null || !steps.isArray()
                || items == null || !items.isArray()) {
            return false;
        }
        for (JsonNode step : steps) {
            if (!isValidStep(step)) {
                return false;
            }
        }
        for (JsonNode item : items) {
            if (!isValidItem(item)) {
                return false;
            }
        }
        JsonNode missingParams = root.get("missing_params");
        if (missingParams != null && !missingParams.isNull()) {
            if (!missingParams.isArray()) {
                return false;
            }
            for (JsonNode missingParam : missingParams) {
                if (!isValidMissingParam(missingParam)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isValidStep(JsonNode step) {
        if (step == null || !step.isObject()) {
            return false;
        }
        JsonNode type = step.get("type");
        JsonNode elapsed = step.get("elapsed_ms");
        if (type == null || !type.isTextual()
                || elapsed == null || !elapsed.isIntegralNumber() || elapsed.longValue() < 0) {
            return false;
        }
        JsonNode itemId = step.get("item_id");
        if (itemId != null && !itemId.isNull() && !itemId.isTextual()) {
            return false;
        }
        JsonNode tool = step.get("tool");
        if (tool != null && !tool.isNull() && !tool.isTextual()) {
            return false;
        }
        JsonNode hitCount = step.get("hit_count");
        return hitCount == null || hitCount.isNull()
                || (hitCount.isIntegralNumber() && hitCount.canConvertToInt() && hitCount.intValue() >= 0);
    }

    private boolean isValidItem(JsonNode item) {
        if (item == null || !item.isObject()) {
            return false;
        }
        JsonNode itemId = item.get("item_id");
        JsonNode status = item.get("status");
        JsonNode citations = item.get("citation_nos");
        if (itemId == null || !itemId.isTextual()
                || status == null || !status.isTextual()
                || citations == null || !citations.isArray()) {
            return false;
        }
        for (JsonNode citationNo : citations) {
            if (citationNo == null || !citationNo.isIntegralNumber()
                    || !citationNo.canConvertToInt() || citationNo.intValue() <= 0) {
                return false;
            }
        }
        return true;
    }

    private boolean isValidMissingParam(JsonNode missingParam) {
        if (missingParam == null || !missingParam.isObject()) {
            return false;
        }
        JsonNode itemId = missingParam.get("item_id");
        JsonNode tool = missingParam.get("tool");
        JsonNode key = missingParam.get("key");
        JsonNode required = missingParam.get("required");
        return itemId != null && itemId.isTextual()
                && tool != null && tool.isTextual()
                && key != null && key.isTextual()
                && required != null && required.isBoolean();
    }
}
