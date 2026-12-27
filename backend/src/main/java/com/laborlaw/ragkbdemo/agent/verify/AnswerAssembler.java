package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import com.laborlaw.ragkbdemo.service.StructuredLegalAnswerParser;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Assembles verified per-item results into a final public answer and safe AgentTrace.
 * Enforces the supportsAgentTrace compatibility switch and prevents unsupported item leakage.
 */
@Component
public class AnswerAssembler {
    private final EvidenceContextFactory evidenceContextFactory;

    public AnswerAssembler(EvidenceContextFactory evidenceContextFactory) {
        this.evidenceContextFactory = Objects.requireNonNull(
                evidenceContextFactory, "evidenceContextFactory must not be null");
    }

    public AssembledAnswer assemble(List<AgentOutcome.ItemResult> itemResults, boolean supportsAgentTrace) {
        return assemble(AgentTrace.Route.AGENT, List.of(), itemResults, supportsAgentTrace);
    }

    public AssembledAnswer assemble(AgentTrace.Route route, List<AgentTrace.Step> steps,
                                    List<AgentOutcome.ItemResult> itemResults, boolean supportsAgentTrace) {
        AgentTrace.Route effectiveRoute = route == null ? AgentTrace.Route.AGENT : route;
        List<AgentTrace.Step> safeSteps = steps == null ? List.of() : List.copyOf(steps);
        List<AgentOutcome.ItemResult> results = itemResults == null ? List.of() : List.copyOf(itemResults);

        if (results.isEmpty()) {
            return insufficient(effectiveRoute, safeSteps, List.of(), List.of(), supportsAgentTrace);
        }

        // Defensively normalize any ANSWERED item missing an actual StructuredLegalAnswer.
        List<AgentOutcome.ItemResult> normalized = new ArrayList<>(results.size());
        List<AgentOutcome.ItemResult> answered = new ArrayList<>();
        List<String> unsupportedIds = new ArrayList<>();
        List<String> missingParamIds = new ArrayList<>();
        List<MissingParam> missingParams = new ArrayList<>();
        Set<MissingParamKey> seenMissing = new LinkedHashSet<>();

        for (AgentOutcome.ItemResult result : results) {
            Objects.requireNonNull(result, "itemResult must not be null");
            AgentTrace.ItemStatus status = result.item().status();
            String itemId = result.item().itemId();
            if (status == AgentTrace.ItemStatus.ANSWERED && result.answer() != null) {
                normalized.add(result);
                answered.add(result);
            } else {
                AgentTrace.ItemStatus safeStatus = status == AgentTrace.ItemStatus.ANSWERED
                        ? AgentTrace.ItemStatus.INSUFFICIENT : status;
                normalized.add(new AgentOutcome.ItemResult(
                        new AgentTrace.Item(itemId, safeStatus, List.of()), null, result.toolResult()));
                if (safeStatus == AgentTrace.ItemStatus.MISSING_PARAMS) {
                    missingParamIds.add(itemId);
                    collectMissingParams(itemId, result.toolResult(), missingParams, seenMissing);
                } else {
                    unsupportedIds.add(itemId);
                }
            }
        }

        boolean hasUnanswered = !unsupportedIds.isEmpty() || !missingParamIds.isEmpty();

        // Compatibility hard constraint: legacy clients require all core items to be supported.
        if (answered.isEmpty() || (!supportsAgentTrace && hasUnanswered)) {
            List<AgentTrace.Item> traceItems = normalized.stream()
                    .map(r -> new AgentTrace.Item(r.item().itemId(), r.item().status(), List.of()))
                    .toList();
            return insufficient(effectiveRoute, safeSteps, traceItems, missingParams, supportsAgentTrace);
        }

        // Select claims within MAX_CLAIMS while ensuring each answered item keeps its primary CONCLUSION claim.
        List<SelectedClaim> selectedClaims = selectClaims(answered);
        if (selectedClaims.isEmpty()) {
            List<AgentTrace.Item> traceItems = normalized.stream()
                    .map(r -> new AgentTrace.Item(r.item().itemId(), AgentTrace.ItemStatus.INSUFFICIENT, List.of()))
                    .toList();
            return insufficient(effectiveRoute, safeSteps, traceItems, missingParams, supportsAgentTrace);
        }

        // Build unified frozen EvidenceContext only from hits referenced by selected ANSWERED claims.
        List<RagRetrievalHit> candidateHits = new ArrayList<>();
        for (SelectedClaim sc : selectedClaims) {
            candidateHits.addAll(sc.claim().citations());
        }
        EvidenceContext unifiedEvidence = evidenceContextFactory.createUnique(candidateHits);
        Map<EvidenceKey, EvidenceContext.Block> unifiedLookup = indexUnified(unifiedEvidence);

        // Keep only claims whose citations all fit in the unified frozen context.
        List<SelectedClaim> groundedClaims = new ArrayList<>();
        Set<String> groundedItemIds = new LinkedHashSet<>();
        for (SelectedClaim sc : selectedClaims) {
            List<RagRetrievalHit> trustedCitations = resolveTrustedCitations(sc.claim().citations(), unifiedLookup);
            if ((sc.claim().claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION
                    || sc.claim().claimType() == StructuredLegalAnswer.ClaimType.LEGAL_BASIS)
                    && trustedCitations.isEmpty()) {
                continue;
            }
            groundedClaims.add(new SelectedClaim(
                    sc.itemId(),
                    new StructuredLegalAnswer.Claim(
                            sc.claim().claimNo(), sc.claim().claimType(), sc.claim().claimText(), trustedCitations)));
            if (sc.claim().claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION) {
                groundedItemIds.add(sc.itemId());
            }
        }

        // Filter out claims belonging to items that lost their grounded CONCLUSION during context bounding.
        List<SelectedClaim> finalSelectedClaims = new ArrayList<>();
        int nextClaimNo = 1;
        Map<String, Set<Integer>> publicCitationsByItem = new LinkedHashMap<>();
        Set<Integer> allPublicCitationNos = new TreeSet<>();
        for (SelectedClaim sc : groundedClaims) {
            if (!groundedItemIds.contains(sc.itemId())) continue;
            finalSelectedClaims.add(new SelectedClaim(
                    sc.itemId(),
                    new StructuredLegalAnswer.Claim(
                            nextClaimNo++, sc.claim().claimType(), sc.claim().claimText(), sc.claim().citations())));
            Set<Integer> itemNos = publicCitationsByItem.computeIfAbsent(sc.itemId(), k -> new TreeSet<>());
            for (RagRetrievalHit hit : sc.claim().citations()) {
                EvidenceContext.Block block = unifiedLookup.get(EvidenceKey.of(hit));
                if (block != null) {
                    itemNos.add(block.citationNo());
                    allPublicCitationNos.add(block.citationNo());
                }
            }
        }

        if (groundedItemIds.isEmpty() || allPublicCitationNos.isEmpty()) {
            List<AgentTrace.Item> traceItems = normalized.stream()
                    .map(r -> new AgentTrace.Item(r.item().itemId(), AgentTrace.ItemStatus.INSUFFICIENT, List.of()))
                    .toList();
            return insufficient(effectiveRoute, safeSteps, traceItems, missingParams, supportsAgentTrace);
        }

        // Recompute unanswered lists in case any item was downgraded during context bounding.
        List<AgentOutcome.ItemResult> finalAnswered = new ArrayList<>();
        List<String> finalUnsupportedIds = new ArrayList<>();
        List<String> finalMissingParamIds = new ArrayList<>();
        List<AgentTrace.Item> finalTraceItems = new ArrayList<>(normalized.size());

        for (AgentOutcome.ItemResult r : normalized) {
            String itemId = r.item().itemId();
            if (r.item().status() == AgentTrace.ItemStatus.ANSWERED && groundedItemIds.contains(itemId)) {
                finalAnswered.add(r);
                finalTraceItems.add(new AgentTrace.Item(
                        itemId, AgentTrace.ItemStatus.ANSWERED,
                        List.copyOf(publicCitationsByItem.getOrDefault(itemId, Set.of()))));
            } else {
                AgentTrace.ItemStatus effectiveStatus = r.item().status() == AgentTrace.ItemStatus.ANSWERED
                        ? AgentTrace.ItemStatus.INSUFFICIENT : r.item().status();
                finalTraceItems.add(new AgentTrace.Item(itemId, effectiveStatus, List.of()));
                if (effectiveStatus == AgentTrace.ItemStatus.MISSING_PARAMS) {
                    finalMissingParamIds.add(itemId);
                } else {
                    finalUnsupportedIds.add(itemId);
                }
            }
        }

        boolean partial = !finalUnsupportedIds.isEmpty() || !finalMissingParamIds.isEmpty();
        if (!supportsAgentTrace && partial) {
            return insufficient(effectiveRoute, safeSteps, finalTraceItems, missingParams, false);
        }

        String partialNotice = partial ? buildPartialNotice(finalUnsupportedIds, finalMissingParamIds) : null;
        String conclusionSummary = buildConclusionSummary(finalAnswered, partialNotice);

        // Build final lists strictly from ANSWERED items only.
        List<String> actionSteps = mergeBoundedUnique(
                finalAnswered.stream().map(r -> r.answer().actionSteps()).toList(),
                StructuredLegalAnswerParser.MAX_ACTION_STEPS, null);
        List<String> evidenceChecklist = mergeBoundedUnique(
                finalAnswered.stream().map(r -> r.answer().evidenceChecklist()).toList(),
                StructuredLegalAnswerParser.MAX_EVIDENCE_CHECKLIST, null);
        List<String> cautions = mergeBoundedUnique(
                finalAnswered.stream().map(r -> r.answer().cautions()).toList(),
                StructuredLegalAnswerParser.MAX_CAUTIONS, partialNotice);

        List<StructuredLegalAnswer.Claim> finalClaims = finalSelectedClaims.stream()
                .map(SelectedClaim::claim).toList();
        StructuredLegalAnswer finalAnswer = new StructuredLegalAnswer(
                conclusionSummary, finalClaims, actionSteps, evidenceChecklist, cautions,
                StructuredLegalAnswer.FIXED_DISCLAIMER);

        List<Integer> publicNosList = List.copyOf(allPublicCitationNos);
        AgentTrace trace = null;
        if (supportsAgentTrace) {
            trace = new AgentTrace(effectiveRoute, partial, safeSteps, finalTraceItems, missingParams);
            trace.validateCitations(publicNosList);
        }

        return new AssembledAnswer(QaAnswerStatus.COMPLETED, finalAnswer, unifiedEvidence,
                publicNosList, trace, partial);
    }

    public AgentOutcome.Completion toCompletion(AssembledAnswer assembled, ChatGenerationResponse generation,
                                                  Duration elapsed) {
        Objects.requireNonNull(assembled, "assembled must not be null");
        if (assembled.status() != QaAnswerStatus.COMPLETED || assembled.answer() == null) {
            throw new IllegalStateException("only COMPLETED assembled answers can produce a Completion");
        }
        return new AgentOutcome.Completion(assembled.answer(), assembled.evidence(), generation, elapsed);
    }

    private AssembledAnswer insufficient(AgentTrace.Route route, List<AgentTrace.Step> steps,
                                         List<AgentTrace.Item> traceItems, List<MissingParam> missingParams,
                                         boolean supportsAgentTrace) {
        AgentTrace trace = null;
        if (supportsAgentTrace) {
            trace = new AgentTrace(route, false, steps, traceItems, missingParams);
            trace.validateCitations(List.of());
        }
        return new AssembledAnswer(QaAnswerStatus.INSUFFICIENT, null,
                new EvidenceContext(List.of()), List.of(), trace, false);
    }

    private List<SelectedClaim> selectClaims(List<AgentOutcome.ItemResult> answered) {
        List<SelectedClaim> selected = new ArrayList<>();
        Set<String> primaryAdded = new LinkedHashSet<>();

        // Pass 1: reserve each answered item's first CONCLUSION claim (with deterministic tool text injected).
        for (AgentOutcome.ItemResult result : answered) {
            if (selected.size() >= StructuredLegalAnswerParser.MAX_CLAIMS) break;
            String itemId = result.item().itemId();
            String toolText = formatToolResult(result.toolResult());
            for (StructuredLegalAnswer.Claim claim : result.answer().claims()) {
                if (claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION) {
                    String text = appendToolText(
                            claim.claimText(), toolText, StructuredLegalAnswerParser.MAX_CLAIM_TEXT_CHARS);
                    selected.add(new SelectedClaim(itemId, new StructuredLegalAnswer.Claim(
                            claim.claimNo(), claim.claimType(), text, claim.citations())));
                    primaryAdded.add(itemId + "#" + claim.claimNo());
                    break;
                }
            }
        }

        // Pass 2: fill remaining claim slots up to MAX_CLAIMS preserving order.
        for (AgentOutcome.ItemResult result : answered) {
            String itemId = result.item().itemId();
            for (StructuredLegalAnswer.Claim claim : result.answer().claims()) {
                if (selected.size() >= StructuredLegalAnswerParser.MAX_CLAIMS) break;
                if (primaryAdded.contains(itemId + "#" + claim.claimNo())) continue;
                selected.add(new SelectedClaim(itemId, claim));
            }
        }
        return selected;
    }

    private String buildConclusionSummary(List<AgentOutcome.ItemResult> answered, String partialNotice) {
        boolean multi = answered.size() > 1;
        StringBuilder combined = new StringBuilder();
        for (AgentOutcome.ItemResult result : answered) {
            if (!combined.isEmpty()) combined.append('\n');
            String toolText = formatToolResult(result.toolResult());
            String part = appendToolText(
                    result.answer().conclusionSummary(), toolText,
                    StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS);
            if (multi) {
                combined.append('[').append(result.item().itemId()).append("] ");
            }
            combined.append(part);
        }
        String text = combined.toString();
        if (partialNotice != null && !partialNotice.isBlank()) {
            text = appendWithCap(text, partialNotice, "；", StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS);
        }
        return truncateCodePoints(text, StructuredLegalAnswerParser.MAX_CONCLUSION_CHARS);
    }

    private String buildPartialNotice(List<String> unsupportedIds, List<String> missingParamIds) {
        List<String> segments = new ArrayList<>();
        if (!unsupportedIds.isEmpty()) {
            segments.add("未形成直接依据项：" + String.join("、", unsupportedIds));
        }
        if (!missingParamIds.isEmpty()) {
            segments.add("待补充参数项：" + String.join("、", missingParamIds));
        }
        return "部分问题暂未给出结论（" + String.join("；", segments) + "），仅展示已获直接依据支持的内容。";
    }

    private String formatToolResult(ToolRegistry.ToolResult toolResult) {
        if (toolResult == null || toolResult.status() != ToolRegistry.Status.CALCULATED) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (toolResult.amount() != null) {
            parts.add("金额" + formatMoney(toolResult.amount()) + "元");
        }
        if (toolResult.months() != null) {
            parts.add("计发月数" + toolResult.months().stripTrailingZeros().toPlainString() + "个月");
        }
        if (toolResult.deadline() != null) {
            parts.add("截止日期" + toolResult.deadline());
        }
        if (parts.isEmpty()) {
            return null;
        }
        return "【服务端核算：" + ruleLabel(toolResult.rule()) + "，" + String.join("，", parts) + "】";
    }

    private String formatMoney(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String ruleLabel(ToolRegistry.Rule rule) {
        return switch (rule) {
            case ART_82_DIFFERENCE_1_TO_11_MONTHS -> "未签书面劳动合同二倍工资差额";
            case ART_47_N -> "经济补偿（N）";
            case N_PLUS_ONE -> "经济补偿及代通知金（N+1）";
            case ART_87_2N -> "违法解除赔偿金（2N）";
            case INJURY_EMPLOYER_30_DAYS -> "工伤认定申请期限（用人单位30日）";
            case INJURY_INDIVIDUAL_ONE_YEAR -> "工伤认定申请期限（个人1年）";
            case LABOR_ARBITRATION_ONE_YEAR -> "劳动仲裁时效（1年）";
        };
    }

    private String appendToolText(String base, String toolText, int maxCodePoints) {
        if (toolText == null || toolText.isBlank()) return base;
        if (base.contains(toolText)) return base;
        return appendWithCap(base, toolText, " ", maxCodePoints);
    }

    private String appendWithCap(String base, String requiredSuffix, String separator, int maxCodePoints) {
        int suffixLen = codePoints(requiredSuffix);
        if (suffixLen >= maxCodePoints) {
            return truncateCodePoints(requiredSuffix, maxCodePoints);
        }
        int sepLen = codePoints(separator);
        int maxBase = maxCodePoints - suffixLen - sepLen;
        if (maxBase <= 0) {
            return requiredSuffix;
        }
        String trimmedBase = truncateCodePoints(base.strip(), maxBase);
        return trimmedBase + separator + requiredSuffix;
    }

    private List<String> mergeBoundedUnique(List<List<String>> sources, int maxItems, String reservedNotice) {
        Set<String> unique = new LinkedHashSet<>();
        int cap = reservedNotice == null ? maxItems : Math.max(0, maxItems - 1);
        for (List<String> list : sources) {
            if (list == null) continue;
            for (String item : list) {
                if (unique.size() >= cap) break;
                if (item != null && !item.isBlank()) {
                    unique.add(truncateCodePoints(item.strip(), StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS));
                }
            }
        }
        if (reservedNotice != null && !reservedNotice.isBlank()) {
            unique.add(truncateCodePoints(reservedNotice.strip(), StructuredLegalAnswerParser.MAX_LIST_ITEM_CHARS));
        }
        return List.copyOf(unique);
    }

    private void collectMissingParams(String itemId, ToolRegistry.ToolResult toolResult,
                                      List<MissingParam> target, Set<MissingParamKey> seen) {
        if (toolResult == null || toolResult.missingParams() == null) return;
        for (MissingParam param : toolResult.missingParams()) {
            if (param == null || !itemId.equals(param.itemId())) continue;
            if (seen.add(new MissingParamKey(param.itemId(), param.tool(), param.key()))) {
                target.add(param);
            }
        }
    }

    private Map<EvidenceKey, EvidenceContext.Block> indexUnified(EvidenceContext evidence) {
        Map<EvidenceKey, EvidenceContext.Block> map = new LinkedHashMap<>();
        for (EvidenceContext.Block block : evidence.blocks()) {
            map.putIfAbsent(EvidenceKey.of(block.hit()), block);
        }
        return map;
    }

    private List<RagRetrievalHit> resolveTrustedCitations(List<RagRetrievalHit> submitted,
                                                            Map<EvidenceKey, EvidenceContext.Block> lookup) {
        List<RagRetrievalHit> resolved = new ArrayList<>();
        Set<EvidenceKey> seen = new LinkedHashSet<>();
        for (RagRetrievalHit hit : submitted) {
            EvidenceKey key = EvidenceKey.of(hit);
            EvidenceContext.Block block = lookup.get(key);
            if (block != null && seen.add(key)) {
                resolved.add(block.hit());
            }
        }
        return List.copyOf(resolved);
    }

    private int codePoints(String value) {
        return value.codePointCount(0, value.length());
    }

    private String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null || maxCodePoints <= 0) return "";
        if (codePoints(value) <= maxCodePoints) return value;
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints)).strip();
    }

    public record AssembledAnswer(
            QaAnswerStatus status,
            StructuredLegalAnswer answer,
            EvidenceContext evidence,
            List<Integer> publicCitationNos,
            AgentTrace agentTrace,
            boolean partial
    ) {
        public AssembledAnswer {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(evidence, "evidence");
            publicCitationNos = List.copyOf(publicCitationNos == null ? List.of() : publicCitationNos);
            if (status == QaAnswerStatus.COMPLETED && answer == null) {
                throw new IllegalArgumentException("COMPLETED assembled answer requires StructuredLegalAnswer");
            }
            if (status == QaAnswerStatus.INSUFFICIENT && (!publicCitationNos.isEmpty() || partial)) {
                throw new IllegalArgumentException("INSUFFICIENT assembled answer must have empty citations and partial=false");
            }
        }
    }

    private record SelectedClaim(String itemId, StructuredLegalAnswer.Claim claim) { }
    private record EvidenceKey(long chunkRefId, long documentVersionId) {
        private static EvidenceKey of(RagRetrievalHit hit) {
            return new EvidenceKey(hit.chunkRefId(), hit.documentVersionId());
        }
    }
    private record MissingParamKey(String itemId, ToolRegistry.Tool tool, MissingParam.Key key) { }
}
