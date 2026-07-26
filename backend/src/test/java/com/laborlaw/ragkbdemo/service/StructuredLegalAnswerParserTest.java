package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructuredLegalAnswerParserTest {

    private final StructuredLegalAnswerParser parser = new StructuredLegalAnswerParser(new ObjectMapper());
    private final EvidenceContext context = new EvidenceContextFactory(properties()).create(List.of(hit(11L), hit(12L)));

    @Test
    void parsesAValidAnswerAndResolvesOnlyTrustedCitations() {
        StructuredLegalAnswer answer = parser.parse(validJson(), context);

        assertThat(answer.conclusionSummary()).isEqualTo("Valid conclusion");
        assertThat(answer.claims()).hasSize(2);
        assertThat(answer.claims().get(0).citations()).containsExactly(context.hitForCitation(1));
        assertThat(answer.disclaimer()).isEqualTo(StructuredLegalAnswer.FIXED_DISCLAIMER);
        assertThat(parser.responseSchema()).contains("\"additionalProperties\":false", "\"claimType\"");
    }

    @Test
    void rejectsMalformedOrSchemaIncompatibleProviderJsonWithoutEchoingIt() {
        assertProtocolFailure("not json");
        assertProtocolFailure("{\"conclusionSummary\":\"x\",\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}");
        assertProtocolFailure(validJson().replace("\"cautions\":[]", "\"cautions\":[],\"providerSource\":\"secret\""));
        assertProtocolFailure(validJson().replace("\"claimNo\":1", "\"claimNo\":null"));
    }

    @Test
    void rejectsInvalidClaimsAndCitations() {
        assertProtocolFailure(validJson().replace("CONCLUSION", "INVENTED"));
        assertProtocolFailure(validJson().replace("CONCLUSION", "conclusion"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[2]", "\"citationNos\":[]"));
        assertProtocolFailure(validJson().replace("\"claimNo\":2", "\"claimNo\":1"));
        assertProtocolFailure(validJson().replace("[1]", "[0]"));
        assertProtocolFailure(validJson().replace("[1]", "[3]"));
        assertProtocolFailure(validJson().replace("[1]", "[1,1]"));
        assertProtocolFailure(validJson().replace("\"citationNos\":[1]", "\"citationNos\":[]"));
    }

    @Test
    void enforcesServerBoundedStringAndListLimits() {
        String tooLong = "x".repeat(StructuredLegalAnswerParser.MAX_CLAIM_TEXT_CHARS + 1);
        assertProtocolFailure(validJson().replace("Conclusion claim", tooLong));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"a\",\"b\",\"c\",\"d\",\"e\",\"f\"]"));
        assertProtocolFailure(validJson().replace("\"actionSteps\":[]", "\"actionSteps\":[\"" + "x".repeat(StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS + 1) + "\"]"));
        assertProtocolFailure(validJson().replace("Valid conclusion", "x".repeat(StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS + 1)));
    }

    private void assertProtocolFailure(String raw) {
        assertThatThrownBy(() -> parser.parse(raw, context))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid structured legal answer")
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(raw));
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
