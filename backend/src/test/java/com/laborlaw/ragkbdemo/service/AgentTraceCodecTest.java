package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AgentTraceCodecTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AgentTraceCodec codec = new AgentTraceCodec(objectMapper);

    @Test
    void roundTripsValidTraceWithAllMissingParamCatalogueTypes() throws Exception {
        AgentTrace trace = new AgentTrace(
                AgentTrace.Route.AGENT,
                true,
                List.of(
                        new AgentTrace.Step(AgentTrace.StepType.ROUTE, null, null, null, 3L),
                        new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 4, 15L),
                        new AgentTrace.Step(AgentTrace.StepType.TOOL, "i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, null, 2L)),
                List.of(
                        new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1, 2)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.MONTHLY_WAGE, true),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_SEVERANCE, MissingParam.Key.SERVICE_MONTHS, false),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.START_DATE, false),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.END_DATE, false),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.EVENT_DATE, true),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.APPLICANT, true)));

        String json = codec.encode(trace);

        assertThat(json)
                .doesNotContain("\"params\"")
                .doesNotContain("continuation")
                .doesNotContain("sessionToken")
                .doesNotContain("chunkRefId")
                .doesNotContain("documentVersionId")
                .doesNotContain("internalId");
        JsonNode root = objectMapper.readTree(json);
        assertThat(root.get("version").intValue()).isEqualTo(1);
        assertThat(root.get("partial").booleanValue()).isTrue();
        assertThat(root.get("missing_params").get(0).get("label").asText()).isEqualTo("月工资");
        assertThat(root.get("missing_params").get(6).get("options")).hasSize(2);
        assertThat(codec.decode(json)).isEqualTo(trace);
    }

    @Test
    void encodesNullAsNullAndDoesNotMutateCallerObjectMapper() {
        objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        AgentTraceCodec isolated = new AgentTraceCodec(objectMapper);

        assertThat(isolated.encode(null)).isNull();
        assertThat(isolated.decode(null)).isNull();
        assertThat(isolated.decode("   ")).isNull();
        assertThat(objectMapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "not-json",
            "[]",
            "{}",
            "{\"version\":0,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}",
            "{\"version\":2,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}",
            "{\"version\":\"1\",\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}",
            "{\"version\":1.0,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}",
            "{\"version\":1,\"route\":\"UNKNOWN\",\"partial\":false,\"steps\":[],\"items\":[]}",
            "{\"version\":1,\"route\":\"AGENT\",\"partial\":\"true\",\"steps\":[],\"items\":[]}",
            "{\"version\":1,\"route\":\"AGENT\",\"partial\":false,\"steps\":[{\"type\":\"TOOL\",\"elapsed_ms\":-1}],\"items\":[]}",
            "{\"version\":1,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[{\"item_id\":\"bad\",\"status\":\"ANSWERED\",\"citation_nos\":[1]}]}",
            "{\"version\":1,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[{\"item_id\":\"i1\",\"status\":\"ANSWERED\",\"citation_nos\":[0]}]}",
            "{\"version\":1,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[],\"missing_params\":[{\"item_id\":\"i1\",\"tool\":\"calc_double_wage\",\"key\":\"unpaid_months\",\"required\":\"true\"}]}"
    })
    void returnsNullSafelyForInvalidOrUnsupportedPayloads(String payload) {
        assertThat(codec.decode(payload)).isNull();
    }

    @Test
    void ignoresExtraUnknownFieldsOnDecodeWithoutExposingThem() {
        String json = """
                {
                  "version": 1,
                  "route": "AGENT",
                  "partial": false,
                  "params": {"monthly_wage": "99999"},
                  "chunkRefId": 123,
                  "steps": [],
                  "items": [{"item_id": "i1", "status": "ANSWERED", "citation_nos": [1]}],
                  "missing_params": []
                }
                """;

        AgentTrace decoded = codec.decode(json);

        assertThat(decoded).isNotNull();
        assertThat(codec.encode(decoded))
                .doesNotContain("99999")
                .doesNotContain("chunkRefId")
                .doesNotContain("\"params\"");
    }

    @Test
    void decodeForAnswerEnforcesPartialStatusAndPublicCitationSubset() {
        String partialJson = codec.encode(new AgentTrace(
                AgentTrace.Route.AGENT, true, List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1))),
                List.of()));

        assertThat(codec.decodeForAnswer(partialJson, QaAnswerStatus.COMPLETED, List.of(1, 2))).isNotNull();
        assertThat(codec.decodeForAnswer(partialJson, QaAnswerStatus.COMPLETED, List.of(2))).isNull();
        assertThat(codec.decodeForAnswer(partialJson, QaAnswerStatus.INSUFFICIENT, List.of(1))).isNull();
        assertThat(codec.decodeForAnswer(partialJson, null, List.of(1))).isNull();
    }
}
