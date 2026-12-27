package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class StructuredLegalAnswerParserTest {

    private final ObjectMapper json = new ObjectMapper();
    private final StructuredLegalAnswerParser parser = new StructuredLegalAnswerParser(new ObjectMapper());
    private final EvidenceContext context = new EvidenceContextFactory(properties()).create(List.of(hit(11L), hit(12L)));

    @Test
    void parsesAValidAnswerAndResolvesOnlyTrustedCitations() {
        StructuredLegalAnswer answer = parser.parse(validJson(), context);

        assertThat(answer.conclusionSummary()).isEqualTo("Valid conclusion");
        assertThat(answer.claims()).hasSize(2);
        assertThat(answer.claims().get(0).citations()).containsExactly(context.hitForCitation(1));
        assertThat(answer.disclaimer()).isEqualTo(StructuredLegalAnswer.FIXED_DISCLAIMER);
    }

    @Test
    void responseSchemaMatchesTheStrictParserContract() {
        JsonNode schema = read(parser.responseSchema());

        assertThat(schema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(schema.path("required")).extracting(JsonNode::asText)
                .containsExactly("conclusionSummary", "claims", "actionSteps", "evidenceChecklist", "cautions");
        assertThat(schema.at("/properties/conclusionSummary/pattern").asText()).contains("\\u3000", "\\u00A0");
        assertThat(schema.at("/properties/claims/items/additionalProperties").asBoolean()).isFalse();
        assertThat(schema.at("/properties/claims/items/required")).extracting(JsonNode::asText)
                .containsExactly("claimNo", "claimType", "claimText", "citationNos");
        assertThat(schema.at("/properties/claims/items/properties/claimText/pattern").asText()).contains("\\u3000", "\\u00A0");
        assertThat(schema.at("/if/properties/conclusionSummary/const").asText()).isEqualTo("INSUFFICIENT");
        assertThat(schema.at("/then/properties/claims/maxItems").asInt(-1)).isZero();
        assertThat(schema.at("/else/properties/claims/minItems").asInt()).isEqualTo(1);
        assertThat(schema.at("/properties/claims/items/properties/claimNo/maximum").asInt())
                .isEqualTo(StructuredLegalAnswerParser.MAX_CLAIMS);
        assertThat(schema.at("/properties/actionSteps/items/pattern").asText()).contains("\\u3000", "\\u00A0");
        assertThat(schema.at("/properties/evidenceChecklist/items/pattern").asText()).contains("\\u3000", "\\u00A0");
        assertThat(schema.at("/properties/cautions/items/pattern").asText()).contains("\\u3000", "\\u00A0");
        assertThat(schema.at("/properties/claims/items/allOf/0/then/properties/citationNos/minItems").asInt())
                .isEqualTo(1);
    }

    @Test
    void rejectsEachMissingRootField() {
        for (String missingField : List.of("conclusionSummary", "claims", "actionSteps", "evidenceChecklist", "cautions")) {
            ObjectNode root = root(validJson());
            root.remove(missingField);
            assertProtocolFailure(write(root));
        }
    }

    @Test
    void appliesStringLimitsByUnicodeCodePoint() {
        String conclusionAtLimit = "😀".repeat(StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS);
        String claimAtLimit = "😀".repeat(StructuredLegalAnswerParser.MAX_CLAIM_TEXT_CHARS);
        String itemAtLimit = "😀".repeat(StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS);
        String atLimit = validJson()
                .replace("Valid conclusion", conclusionAtLimit)
                .replace("Conclusion claim", claimAtLimit)
                .replace("\"actionSteps\":[]", "\"actionSteps\":[\"" + itemAtLimit + "\"]");

        assertThatCode(() -> parser.parse(atLimit, context)).doesNotThrowAnyException();
        assertProtocolFailure(validJson().replace("Valid conclusion", conclusionAtLimit + "😀"));
        assertProtocolFailure(validJson().replace("Conclusion claim", claimAtLimit + "😀"));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"" + itemAtLimit + "😀\"]"));
    }

    @Test
    void rejectsUnicodeWhitespaceOnlyStringsButAcceptsMixedText() {
        assertProtocolFailure(validJson().replace("Valid conclusion", "　"));
        assertProtocolFailure(validJson().replace("Conclusion claim", " "));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"　\"]"));
        assertThatCode(() -> parser.parse(validJson().replace("Valid conclusion", " legal text　"), context))
                .doesNotThrowAnyException();
    }
    @Test
    void rejectsMalformedUnknownAndMissingProviderFieldsWithoutEchoingThem() {
        assertProtocolFailure("not json");
        assertProtocolFailure("{\"conclusionSummary\":\"x\",\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}");
        assertProtocolFailure(validJson().replace("\"cautions\":[]", "\"cautions\":[],\"providerSource\":\"secret\""));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[1],\"nested\":{}"));
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":null"));
    }

    @Test
    void rejectsEachMissingClaimField() {
        for (String missingField : List.of("claimNo", "claimType", "claimText", "citationNos")) {
            ObjectNode root = root(validJson());
            ((ObjectNode) root.withArray("claims").get(0)).remove(missingField);
            assertProtocolFailure(write(root));
        }
    }

    @Test
    void rejectsScalarCoercionAndWrongJsonTypesWithoutEchoingProviderContent() {
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":1.9"));
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":\"1\""));
        assertProtocolFailure(validJson().replace("\"conclusionSummary\":\"Valid conclusion\"", "\"conclusionSummary\":123"));
        assertProtocolFailure(validJson().replace("\"claimText\":\"Conclusion claim\"", "\"claimText\":true"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":\"1\""));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":null"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[null]"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[\"1\"]"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[1.9]"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[true]"));
    }

    @Test
    void rejectsInvalidClaimsAndCitations() {
        assertProtocolFailure(validJson().replace("CONCLUSION", "INVENTED"));
        assertProtocolFailure(validJson().replace("CONCLUSION", "conclusion"));
        assertUnsupportedCoreConclusion(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[]"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[2]", "\"citationNos\":[]"));
        assertProtocolFailure(validJson().replace("\"claimNo\":2", "\"claimNo\":1"));
        assertProtocolFailure(validJson().replace("[1]", "[0]"));
        assertProtocolFailure(validJson().replace("[1]", "[3]"));
        assertProtocolFailure(validJson().replace("[1]", "[1,1]"));
    }

    @Test
    void classifiesMissingGroundedConclusionAsInsufficientRatherThanProtocolInvalid() {
        ObjectNode emptyClaims = root(validJson());
        emptyClaims.putArray("claims");
        assertUnsupportedCoreConclusion(write(emptyClaims));
        assertUnsupportedCoreConclusion(validJson()
                .replace("CONCLUSION", "PROCEDURE")
                .replace("LEGAL_BASIS", "RISK"));
        assertUnsupportedCoreConclusion(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[]"));
    }

    @Test
    void insufficientMarkerCannotBePromotedToACompletedAnswerByAddingCitations() {
        assertUnsupportedCoreConclusion(validJson().replace("Valid conclusion", "INSUFFICIENT"));
    }

    @Test
    void rejectsClaimNumbersOutsideTheStorageSafeBound() {
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":13"));
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":65535"));
    }
    @Test
    void enforcesServerBoundedStringAndListLimits() {
        String tooLong = "x".repeat(StructuredLegalAnswerParser.MAX_CLAIM_TEXT_CHARS + 1);
        assertProtocolFailure(validJson().replace("Conclusion claim", tooLong));
        assertProtocolFailure(validJson().replace("Valid conclusion", "x".repeat(StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS + 1)));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]"));
        assertProtocolFailure(validJson().replace("\"evidenceChecklist\":[]", "\"evidenceChecklist\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\",\"g\",\"h\",\"i\"]"));
        assertProtocolFailure(validJson().replace("\"cautions\":[]", "\"cautions\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]"));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"" + "x".repeat(StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS + 1) + "\"]"));
        assertProtocolFailure(validJson().replace("\"evidenceChecklist\":[]", "\"evidenceChecklist\":[\"" + "x".repeat(StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS + 1) + "\"]"));
    }

    @Test
    void rejectsExcessiveClaimCounts() {
        ObjectNode root = root(validJson());
        ArrayNode claims = root.withArray("claims");
        while (claims.size() <= StructuredLegalAnswerParser.MAX_CLAIMS) {
            ObjectNode copy = ((ObjectNode) claims.get(0)).deepCopy();
            copy.put("claimNo", claims.size() + 1);
            claims.add(copy);
        }

        assertProtocolFailure(write(root));
    }

    @Test
    void exposesReusableStrictValidationHelpersWithoutChangingFastPath() {
        assertThat(parser.resolveCitations(List.of(1, 2), context))
                .containsExactly(context.hitForCitation(1), context.hitForCitation(2));
        assertThatThrownBy(() -> parser.resolveCitations(List.of(1, 1), context))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid structured legal answer");
        assertThatThrownBy(() -> parser.resolveCitations(List.of(3), context))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid structured legal answer");
        assertThat(parser.validateBoundedText("  legal  ", 10)).isEqualTo("legal");
        assertThat(parser.validateBoundedList(List.of("a", "b"), 2)).containsExactly("a", "b");
        assertThat(StructuredLegalAnswerParser.strictObjectMapper(new ObjectMapper())).isNotNull();
        assertThat(StructuredLegalAnswerParser.jsonNonBlankPattern()).contains("\\u3000", "\\u00A0");
    }

    private void assertProtocolFailure(String raw) {
        assertThatThrownBy(() -> parser.parse(raw, context))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(StructuredLegalAnswerParser.UnsupportedCoreConclusionException.class)
                .hasMessage("invalid structured legal answer")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(raw));
    }

    private void assertUnsupportedCoreConclusion(String raw) {
        assertThatThrownBy(() -> parser.parse(raw, context))
                .isInstanceOf(StructuredLegalAnswerParser.UnsupportedCoreConclusionException.class)
                .hasMessage("unsupported core conclusion")
                .hasNoCause()
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(raw));
    }
    private ObjectNode root(String raw) {
        return (ObjectNode) read(raw);
    }

    private JsonNode read(String raw) {
        try {
            return json.readTree(raw);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private String write(JsonNode node) {
        try {
            return json.writeValueAsString(node);
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private String validJson() {
        return """
                {"conclusionSummary":"Valid conclusion","claims":[
                  {"claimNo":1,"claimType":"CONCLUSION","claimText":"Conclusion claim","citationNos":[1]},
                  {"claimNo":2,"claimType":"LEGAL_BASIS","claimText":"Legal basis claim","citationNos":[2]}
                ],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                """;
    }

    private QaAskProperties properties() {
        QaAskProperties properties = new QaAskProperties();
        properties.setMaxQuoteChars(100);
        properties.setMaxContextChars(2000);
        return properties;
    }

    private RagRetrievalHit hit(Long chunkRefId) {
        return new RagRetrievalHit(chunkRefId, 20L + chunkRefId, 0.91,
                "Labor Contract Law", "LAW", "Chapter Two", "Article 19",
                "https://example.test/law", "trusted quote", 1, LocalDate.of(2020, 1, 1), null);
    }
}
