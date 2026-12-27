package com.laborlaw.ragkbdemo.agent.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import com.laborlaw.ragkbdemo.service.StructuredLegalAnswerParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ItemResponseParserTest {
    private final ObjectMapper json = new ObjectMapper();
    private final StructuredLegalAnswerParser fastParser = new StructuredLegalAnswerParser(new ObjectMapper());
    private final ItemResponseParser parser = new ItemResponseParser(new ObjectMapper(), fastParser);
    private final EvidenceContext context = new EvidenceContextFactory(properties()).create(List.of(hit(11L), hit(12L)));

    @Test
    void responseSchemaIsIndependentFromFastPathAndStrict() throws Exception {
        JsonNode itemSchema = json.readTree(parser.responseSchema());
        JsonNode fastSchema = json.readTree(fastParser.responseSchema());

        assertThat(itemSchema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(itemSchema.path("required")).extracting(JsonNode::asText)
                .containsExactly("item_id", "status", "conclusionSummary", "claims",
                        "actionSteps", "evidenceChecklist", "cautions");
        assertThat(itemSchema.at("/properties/status/enum")).extracting(JsonNode::asText)
                .containsExactly("ANSWERED", "INSUFFICIENT", "MISSING_PARAMS", "REFUSED");
        assertThat(itemSchema.at("/properties/claims/items/additionalProperties").asBoolean()).isFalse();
        assertThat(itemSchema.at("/if/properties/status/const").asText()).isEqualTo("ANSWERED");
        assertThat(itemSchema.at("/then/properties/claims/minItems").asInt()).isEqualTo(1);
        assertThat(itemSchema.at("/else/properties/claims/maxItems").asInt(-1)).isZero();

        // Fast Path schema remains untouched.
        assertThat(fastSchema.path("required")).extracting(JsonNode::asText)
                .doesNotContain("item_id", "status");
    }

    @Test
    void itemPromptIncludesSafeToolRuleWithoutExposingNumericToolValues() {
        AgentPlan.Item item = new AgentPlan.Item("i2", "未签合同二倍工资怎么算", List.of(),
                ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS);
        ToolRegistry.ToolResult toolResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.CALCULATED, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                new BigDecimal("18888.00"), new BigDecimal("3"), null, List.of());

        String prompt = ItemPrompt.userPrompt(item, context, toolResult);

        assertThat(prompt)
                .contains("item_id: i2", "tool_rule: ART_82_DIFFERENCE_1_TO_11_MONTHS", "tool_status: CALCULATED")
                .doesNotContain("18888");
        assertThat(ItemPrompt.systemInstructions()).contains("item_id", "ANSWERED", "MISSING_PARAMS", "REFUSED");
    }

    @Test
    void parsesValidAnsweredItemAndResolvesCitations() {
        ItemResponseParser.ParsedItemResponse parsed = parser.parse(validAnsweredJson("i1"), "i1", context);

        assertThat(parsed.itemId()).isEqualTo("i1");
        assertThat(parsed.status()).isEqualTo(AgentTrace.ItemStatus.ANSWERED);
        assertThat(parsed.citationNos()).containsExactly(1, 2);
        assertThat(parsed.answer()).isNotNull();
        assertThat(parsed.answer().disclaimer()).isEqualTo(StructuredLegalAnswer.FIXED_DISCLAIMER);
        assertThat(parsed.answer().claims().get(0).citations()).containsExactly(context.hitForCitation(1));
    }

    @Test
    void parsesNonAnsweredStatusesWithEmptyPayload() {
        for (AgentTrace.ItemStatus status : List.of(
                AgentTrace.ItemStatus.INSUFFICIENT,
                AgentTrace.ItemStatus.MISSING_PARAMS,
                AgentTrace.ItemStatus.REFUSED)) {
            String raw = """
                    {"item_id":"i2","status":"%s","conclusionSummary":"%s",
                     "claims":[],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                    """.formatted(status.name(), status.name());
            ItemResponseParser.ParsedItemResponse parsed = parser.parse(raw, "i2", context);

            assertThat(parsed.itemId()).isEqualTo("i2");
            assertThat(parsed.status()).isEqualTo(status);
            assertThat(parsed.answer()).isNull();
            assertThat(parsed.citationNos()).isEmpty();
        }
    }

    @Test
    void rejectsNonAnsweredStatusCarryingClaimsOrActionSteps() {
        String raw = validAnsweredJson("i1").replace("\"ANSWERED\"", "\"INSUFFICIENT\"");
        assertInvalid(raw, "i1");

        String withAction = """
                {"item_id":"i1","status":"MISSING_PARAMS","conclusionSummary":"缺参",
                 "claims":[],"actionSteps":["补充参数"],"evidenceChecklist":[],"cautions":[]}
                """;
        assertInvalid(withAction, "i1");
    }

    @Test
    void downgradesAnsweredWithInsufficientMarkerOrNoGroundedConclusion() {
        ItemResponseParser.ParsedItemResponse marker = parser.parse(
                validAnsweredJson("i1").replace("Valid conclusion", "INSUFFICIENT"), "i1", context);
        assertThat(marker.status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(marker.answer()).isNull();
        assertThat(marker.citationNos()).isEmpty();

        ItemResponseParser.ParsedItemResponse ungroundedConclusion = parser.parse(
                validAnsweredJson("i1").replace("\"citationNos\":[1]", "\"citationNos\":[]"), "i1", context);
        assertThat(ungroundedConclusion.status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(ungroundedConclusion.answer()).isNull();
    }

    @Test
    void rejectsCrossItemIdMismatchUnknownFieldsCoercionAndInvalidCitations() {
        assertInvalid(validAnsweredJson("i2"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"cautions\":[]", "\"cautions\":[],\"extra\":\"secret\""), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"claimNo\":1", "\"claimNo\":\"1\""), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"claimNo\":1", "\"claimNo\":1.5"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"status\":\"ANSWERED\"", "\"status\":\"FAILED\""), "i1");
        assertInvalid(validAnsweredJson("i1").replace("[1]", "[3]"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("[1]", "[1,1]"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("[1]", "[0]"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"citationNos\":[2]", "\"citationNos\":[]"), "i1");
        assertInvalid(validAnsweredJson("i1").replace("\"claimNo\":2", "\"claimNo\":1"), "i1");
    }

    @Test
    void enforcesUnicodeCodePointLimitsAndRejectsUnicodeWhitespaceOnly() {
        String over = "😀".repeat(StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS + 1);
        assertInvalid(validAnsweredJson("i1").replace("Valid conclusion", over), "i1");
        assertInvalid(validAnsweredJson("i1").replace("Valid conclusion", "　"), "i1");
    }

    @Test
    void rejectsMissingRequiredRootFields() throws Exception {
        for (String field : List.of("item_id", "status", "conclusionSummary", "claims",
                "actionSteps", "evidenceChecklist", "cautions")) {
            ObjectNode root = (ObjectNode) json.readTree(validAnsweredJson("i1"));
            root.remove(field);
            assertInvalid(json.writeValueAsString(root), "i1");
        }
    }

    private void assertInvalid(String raw, String expectedItemId) {
        assertThatThrownBy(() -> parser.parse(raw, expectedItemId, context))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid item legal answer")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(raw));
    }

    private String validAnsweredJson(String itemId) {
        return """
                {"item_id":"%s","status":"ANSWERED","conclusionSummary":"Valid conclusion","claims":[
                  {"claimNo":1,"claimType":"CONCLUSION","claimText":"Conclusion claim","citationNos":[1]},
                  {"claimNo":2,"claimType":"LEGAL_BASIS","claimText":"Legal basis claim","citationNos":[2]}
                ],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                """.formatted(itemId);
    }

    private QaAskProperties properties() {
        QaAskProperties properties = new QaAskProperties();
        properties.setMaxQuoteChars(100);
        properties.setMaxContextChars(2000);
        return properties;
    }

    private RagRetrievalHit hit(Long chunkRefId) {
        return new RagRetrievalHit(chunkRefId, 20L + chunkRefId, 0.91,
                "Labor Contract Law", "LAW", "Chapter Two", "Article 82",
                "https://example.test/law", "trusted quote", 1, LocalDate.of(2008, 1, 1), null);
    }
}
