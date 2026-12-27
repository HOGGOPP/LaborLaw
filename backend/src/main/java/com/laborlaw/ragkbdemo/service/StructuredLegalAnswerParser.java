package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
public class StructuredLegalAnswerParser {
    public static final int MAX_CONCLUSION_CHARS = 1_000;
    public static final int MAX_CLAIM_TEXT_CHARS = 1_000;
    public static final int MAX_LIST_ITEM_CHARS = 500;
    public static final int MAX_CLAIMS = 12;
    public static final int MAX_ACTION_STEPS = 5;
    public static final int MAX_EVIDENCE_CHECKLIST = 8;
    public static final int MAX_CAUTIONS = 5;

    private static final String NON_BLANK_PATTERN = ".*[^\\u0009-\\u000D\\u001C-\\u001F\\u0020\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000].*";
    private static final String JSON_NON_BLANK_PATTERN = NON_BLANK_PATTERN.replace("\\", "\\\\");
    private static final String RESPONSE_SCHEMA = """
            {"type":"object",
             "if":{"properties":{"conclusionSummary":{"const":"INSUFFICIENT"}}},
             "then":{"properties":{"claims":{"maxItems":0},"actionSteps":{"maxItems":0},"evidenceChecklist":{"maxItems":0},"cautions":{"maxItems":0}}},
             "else":{"properties":{"claims":{"minItems":1}}},
             "additionalProperties":false,"required":["conclusionSummary","claims","actionSteps","evidenceChecklist","cautions"],"properties":{"conclusionSummary":{"type":"string","minLength":1,"maxLength":1000,"pattern":"%1$s"},"claims":{"type":"array","maxItems":12,"items":{"type":"object","additionalProperties":false,"required":["claimNo","claimType","claimText","citationNos"],"properties":{"claimNo":{"type":"integer","minimum":1,"maximum":12},"claimType":{"type":"string","enum":["CONCLUSION","LEGAL_BASIS","PROCEDURE","RISK"]},"claimText":{"type":"string","minLength":1,"maxLength":1000,"pattern":"%1$s"},"citationNos":{"type":"array","uniqueItems":true,"items":{"type":"integer","minimum":1}}},"allOf":[{"if":{"properties":{"claimType":{"enum":["CONCLUSION","LEGAL_BASIS"]}},"required":["claimType"]},"then":{"properties":{"citationNos":{"minItems":1}}}}]}},"actionSteps":{"type":"array","maxItems":5,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}},"evidenceChecklist":{"type":"array","maxItems":8,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}},"cautions":{"type":"array","maxItems":5,"items":{"type":"string","minLength":1,"maxLength":500,"pattern":"%1$s"}}}}
            """.trim().formatted(JSON_NON_BLANK_PATTERN);

    private final ObjectMapper parserMapper;

    public StructuredLegalAnswerParser(ObjectMapper objectMapper) {
        this.parserMapper = strictObjectMapper(objectMapper);
    }

    public static ObjectMapper strictObjectMapper(ObjectMapper objectMapper) {
        if (objectMapper == null) throw new IllegalArgumentException("objectMapper must not be null");
        ObjectMapper strict = objectMapper.copy()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        strict.coercionConfigFor(LogicalType.Integer)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail);
        strict.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        return strict;
    }

    public static String jsonNonBlankPattern() { return JSON_NON_BLANK_PATTERN; }

    public String responseSchema() { return RESPONSE_SCHEMA; }

    public StructuredLegalAnswer parse(String rawResponse, EvidenceContext context) {
        if (rawResponse == null || rawResponse.isBlank() || context == null) throw invalid();
        try {
            return validate(parserMapper.readValue(rawResponse, ProviderAnswer.class), context);
        } catch (UnsupportedCoreConclusionException ex) {
            throw ex;
        } catch (Exception ignored) {
            throw invalid();
        }
    }

    private StructuredLegalAnswer validate(ProviderAnswer provider, EvidenceContext context) {
        String conclusion = bounded(provider.conclusionSummary(), MAX_CONCLUSION_CHARS);
        if (provider.claims() == null || provider.claims().size() > MAX_CLAIMS) throw invalid();
        if (provider.claims().isEmpty() || "INSUFFICIENT".equals(conclusion.strip())) {
            throw unsupportedCoreConclusion();
        }
        Set<Integer> claimNumbers = new HashSet<>();
        List<StructuredLegalAnswer.Claim> claims = new ArrayList<>();
        boolean groundedConclusion = false;
        for (ProviderClaim claim : provider.claims()) {
            if (claim == null || claim.claimNo() <= 0 || claim.claimNo() > MAX_CLAIMS
                    || !claimNumbers.add(claim.claimNo())) throw invalid();
            StructuredLegalAnswer.ClaimType type = claimType(claim.claimType());
            List<RagRetrievalHit> citations = citations(claim.citationNos(), context);
            if (type == StructuredLegalAnswer.ClaimType.CONCLUSION && citations.isEmpty())
                throw unsupportedCoreConclusion();
            if (type == StructuredLegalAnswer.ClaimType.LEGAL_BASIS && citations.isEmpty()) throw invalid();
            if (type == StructuredLegalAnswer.ClaimType.CONCLUSION) groundedConclusion = true;
            claims.add(new StructuredLegalAnswer.Claim(
                    claim.claimNo(), type, bounded(claim.claimText(), MAX_CLAIM_TEXT_CHARS), citations));
        }
        if (!groundedConclusion) throw unsupportedCoreConclusion();
        return new StructuredLegalAnswer(conclusion, claims,
                boundedList(provider.actionSteps(), MAX_ACTION_STEPS),
                boundedList(provider.evidenceChecklist(), MAX_EVIDENCE_CHECKLIST),
                boundedList(provider.cautions(), MAX_CAUTIONS), StructuredLegalAnswer.FIXED_DISCLAIMER);
    }

    private StructuredLegalAnswer.ClaimType claimType(String raw) {
        try {
            return StructuredLegalAnswer.ClaimType.valueOf(raw == null ? "" : raw);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    public List<RagRetrievalHit> resolveCitations(List<Integer> citationNos, EvidenceContext context) {
        return citations(citationNos, context);
    }

    public List<String> validateBoundedList(List<String> values, int maximumItems) {
        return boundedList(values, maximumItems);
    }

    public String validateBoundedText(String value, int maximumChars) {
        return bounded(value, maximumChars);
    }

    private List<RagRetrievalHit> citations(List<Integer> citationNos, EvidenceContext context) {
        if (citationNos == null || context == null) throw invalid();
        Set<Integer> unique = new HashSet<>();
        List<RagRetrievalHit> resolved = new ArrayList<>();
        for (Integer citationNo : citationNos) {
            if (citationNo == null || citationNo <= 0 || !unique.add(citationNo)) throw invalid();
            try {
                resolved.add(context.hitForCitation(citationNo));
            } catch (IllegalArgumentException ex) {
                throw invalid();
            }
        }
        return List.copyOf(resolved);
    }

    private List<String> boundedList(List<String> values, int maximumItems) {
        if (values == null || values.size() > maximumItems) throw invalid();
        List<String> bounded = new ArrayList<>();
        for (String value : values) bounded.add(bounded(value, MAX_LIST_ITEM_CHARS));
        return List.copyOf(bounded);
    }

    private String bounded(String value, int maximumChars) {
        if (value == null || codePoints(value) > maximumChars || isUnicodeBlank(value)) throw invalid();
        return value.strip();
    }

    private int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    private boolean isUnicodeBlank(String value) {
        return value.codePoints().allMatch(codePoint -> Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint));
    }

    private IllegalArgumentException invalid() { return new IllegalArgumentException("invalid structured legal answer"); }

    private UnsupportedCoreConclusionException unsupportedCoreConclusion() {
        return new UnsupportedCoreConclusionException();
    }

    public static final class UnsupportedCoreConclusionException extends IllegalArgumentException {
        public UnsupportedCoreConclusionException() {
            super("unsupported core conclusion");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record ProviderAnswer(String conclusionSummary, List<ProviderClaim> claims,
                                  List<String> actionSteps, List<String> evidenceChecklist,
                                  List<String> cautions) { }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record ProviderClaim(int claimNo, String claimType, String claimText,
                                 List<Integer> citationNos) { }
}
