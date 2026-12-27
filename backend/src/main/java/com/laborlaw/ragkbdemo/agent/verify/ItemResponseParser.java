package com.laborlaw.ragkbdemo.agent.verify;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.StructuredLegalAnswerParser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Strict parser for agentic item-level JSON output. Independent of the Fast Path schema. */
@Component
public class ItemResponseParser {
    private static final String ITEM_ID_PATTERN = "^(?:i|q|item[-_]?)[1-9][0-9]{0,2}$";
    private static final String RESPONSE_SCHEMA = """
            {"type":"object",
             "additionalProperties":false,
             "required":["item_id","status","conclusionSummary","claims","actionSteps","evidenceChecklist","cautions"],
             "if":{"properties":{"status":{"const":"ANSWERED"}},"required":["status"]},
             "then":{"properties":{"claims":{"minItems":1}}},
             "else":{"properties":{"claims":{"maxItems":0},"actionSteps":{"maxItems":0},"evidenceChecklist":{"maxItems":0},"cautions":{"maxItems":0}}},
             "properties":{
               "item_id":{"type":"string","pattern":"%2$s"},
               "status":{"type":"string","enum":["ANSWERED","INSUFFICIENT","MISSING_PARAMS","REFUSED"]},
               "conclusionSummary":{"type":"string","minLength":1,"maxLength":1000,"pattern":"%1$s"},
               "claims":{"type":"array","maxItems":12,"items":{"type":"object","additionalProperties":false,"required":["claimNo","claimType","claimText","citationNos"],"properties":{"claimNo":{"type":"integer","minimum":1,"maximum":12},"claimType":{"type":"string","enum":["CONCLUSION","LEGAL_BASIS","PROCEDURE","RISK"]},"claimText":{"type":"string","minLength":1,"maxLength":1000,"pattern":"%1$s"},"citationNos":{"type":"array","uniqueItems":true,"items":{"type":"integer","minimum":1}}},"allOf":[{"if":{"properties":{"claimType":{"enum":["CONCLUSION","LEGAL_BASIS"]}},"required":["claimType"]},"then":{"properties":{"citationNos":{"minItems":1}}}}]}},
               "actionSteps":{"type":"array","maxItems":5,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}},
               "evidenceChecklist":{"type":"array","maxItems":8,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}},
               "cautions":{"type":"array","maxItems":5,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}}
             }}
            """.trim().formatted(StructuredLegalAnswerParser.jsonNonBlankPattern(), ITEM_ID_PATTERN);

    private static final Set<AgentTrace.ItemStatus> ALLOWED_MODEL_STATUSES = Set.of(
            AgentTrace.ItemStatus.ANSWERED,
            AgentTrace.ItemStatus.INSUFFICIENT,
            AgentTrace.ItemStatus.MISSING_PARAMS,
            AgentTrace.ItemStatus.REFUSED
    );

    private final ObjectMapper parserMapper;
    private final StructuredLegalAnswerParser structuredParser;

    public ItemResponseParser(ObjectMapper objectMapper) {
        this(objectMapper, new StructuredLegalAnswerParser(objectMapper));
    }

    @Autowired
    public ItemResponseParser(ObjectMapper objectMapper, StructuredLegalAnswerParser structuredParser) {
        this.parserMapper = StructuredLegalAnswerParser.strictObjectMapper(objectMapper);
        this.structuredParser = Objects.requireNonNull(structuredParser, "structuredParser must not be null");
    }

    public String responseSchema() { return RESPONSE_SCHEMA; }

    public ParsedItemResponse parse(String rawResponse, AgentPlan.Item item, EvidenceContext context) {
        if (item == null) throw invalid();
        return parse(rawResponse, item.itemId(), context);
    }

    public ParsedItemResponse parse(String rawResponse, String expectedItemId, EvidenceContext context) {
        if (rawResponse == null || rawResponse.isBlank() || expectedItemId == null || context == null) {
            throw invalid();
        }
        try {
            ProviderItemAnswer provider = parserMapper.readValue(rawResponse, ProviderItemAnswer.class);
            return validate(provider, expectedItemId, context);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        } catch (Exception ignored) {
            throw invalid();
        }
    }

    private ParsedItemResponse validate(ProviderItemAnswer provider, String expectedItemId, EvidenceContext context) {
        if (provider == null || provider.itemId() == null || !provider.itemId().equals(expectedItemId)) {
            throw invalid();
        }
        AgentTrace.ItemStatus status = parseStatus(provider.status());
        String conclusion = structuredParser.validateBoundedText(
                provider.conclusionSummary(), StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS);

        if (provider.claims() == null || provider.claims().size() > StructuredLegalAnswerParser.MAX_CLAIMS) {
            throw invalid();
        }
        List<String> actionSteps = structuredParser.validateBoundedList(
                provider.actionSteps(), StructuredLegalAnswerParser.MAX_ACTION_STEPS);
        List<String> evidenceChecklist = structuredParser.validateBoundedList(
                provider.evidenceChecklist(), StructuredLegalAnswerParser.MAX_EVIDENCE_CHECKLIST);
        List<String> cautions = structuredParser.validateBoundedList(
                provider.cautions(), StructuredLegalAnswerParser.MAX_CAUTIONS);

        if (status != AgentTrace.ItemStatus.ANSWERED) {
            if (!provider.claims().isEmpty() || !actionSteps.isEmpty()
                    || !evidenceChecklist.isEmpty() || !cautions.isEmpty()) {
                throw invalid();
            }
            return new ParsedItemResponse(expectedItemId, status, null, List.of());
        }

        if (provider.claims().isEmpty() || "INSUFFICIENT".equals(conclusion.strip())) {
            return new ParsedItemResponse(expectedItemId, AgentTrace.ItemStatus.INSUFFICIENT, null, List.of());
        }

        Set<Integer> claimNumbers = new HashSet<>();
        Set<Integer> allCitationNos = new LinkedHashSet<>();
        List<StructuredLegalAnswer.Claim> claims = new ArrayList<>();
        boolean groundedConclusion = false;

        for (ProviderClaim claim : provider.claims()) {
            if (claim == null || claim.claimNo() <= 0 || claim.claimNo() > StructuredLegalAnswerParser.MAX_CLAIMS
                    || !claimNumbers.add(claim.claimNo())) {
                throw invalid();
            }
            StructuredLegalAnswer.ClaimType type = parseClaimType(claim.claimType());
            List<RagRetrievalHit> citations = structuredParser.resolveCitations(claim.citationNos(), context);
            if (type == StructuredLegalAnswer.ClaimType.LEGAL_BASIS && citations.isEmpty()) {
                throw invalid();
            }
            if (type == StructuredLegalAnswer.ClaimType.CONCLUSION) {
                if (citations.isEmpty()) {
                    return new ParsedItemResponse(expectedItemId, AgentTrace.ItemStatus.INSUFFICIENT, null, List.of());
                }
                groundedConclusion = true;
            }
            allCitationNos.addAll(claim.citationNos());
            String claimText = structuredParser.validateBoundedText(
                    claim.claimText(), StructuredLegalAnswerParser.MAX_CLAIM_TEXT_CHARS);
            claims.add(new StructuredLegalAnswer.Claim(claim.claimNo(), type, claimText, citations));
        }

        if (!groundedConclusion) {
            return new ParsedItemResponse(expectedItemId, AgentTrace.ItemStatus.INSUFFICIENT, null, List.of());
        }

        StructuredLegalAnswer answer = new StructuredLegalAnswer(
                conclusion, claims, actionSteps, evidenceChecklist, cautions,
                StructuredLegalAnswer.FIXED_DISCLAIMER);
        return new ParsedItemResponse(expectedItemId, AgentTrace.ItemStatus.ANSWERED, answer, List.copyOf(allCitationNos));
    }

    private AgentTrace.ItemStatus parseStatus(String raw) {
        try {
            AgentTrace.ItemStatus status = AgentTrace.ItemStatus.valueOf(raw == null ? "" : raw);
            if (!ALLOWED_MODEL_STATUSES.contains(status)) throw invalid();
            return status;
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private StructuredLegalAnswer.ClaimType parseClaimType(String raw) {
        try {
            return StructuredLegalAnswer.ClaimType.valueOf(raw == null ? "" : raw);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private IllegalArgumentException invalid() {
        return new IllegalArgumentException("invalid item legal answer");
    }

    public record ParsedItemResponse(String itemId, AgentTrace.ItemStatus status,
                                     StructuredLegalAnswer answer, List<Integer> citationNos) {
        public ParsedItemResponse {
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            Objects.requireNonNull(status, "status");
            citationNos = List.copyOf(citationNos == null ? List.of() : citationNos);
            if (status == AgentTrace.ItemStatus.ANSWERED && answer == null) {
                throw new IllegalArgumentException("answered item requires answer");
            }
            if (status != AgentTrace.ItemStatus.ANSWERED && (answer != null || !citationNos.isEmpty())) {
                throw new IllegalArgumentException("non-answered item must not carry answer or citations");
            }
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record ProviderItemAnswer(
            @JsonProperty("item_id") String itemId,
            String status,
            String conclusionSummary,
            List<ProviderClaim> claims,
            List<String> actionSteps,
            List<String> evidenceChecklist,
            List<String> cautions
    ) { }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record ProviderClaim(
            int claimNo,
            String claimType,
            String claimText,
            List<Integer> citationNos
    ) { }
}
