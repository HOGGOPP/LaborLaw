package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.ItemVerifier;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies one plan item against frozen evidence and, when applicable, the authoritative server ToolResult.
 * Never allows model text to fabricate or override deterministic tool values.
 */
@Component
public class DefaultItemVerifier implements ItemVerifier {
    private static final Pattern YUAN_PATTERN = Pattern.compile("(\\d{1,3}(?:,\\d{3})+|\\d+)(\\.\\d+)?\\s*(万)?\\s*元");
    private static final Pattern MONTHS_PATTERN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*个月");
    private static final Pattern DATE_PATTERN = Pattern.compile("(\\d{4})[-/年](\\d{1,2})[-/月](\\d{1,2})日?");

    private final DirectSupportCheck directSupportCheck;

    public DefaultItemVerifier() {
        this(new DirectSupportCheck());
    }

    @Autowired
    public DefaultItemVerifier(DirectSupportCheck directSupportCheck) {
        this.directSupportCheck = Objects.requireNonNull(directSupportCheck, "directSupportCheck must not be null");
    }

    @Override
    public AgentOutcome.ItemResult verify(AgentPlan.Item item, EvidenceContext evidence,
                                          StructuredLegalAnswer candidate, ToolRegistry.ToolResult toolResult,
                                          RequestBudget budget) {
        Objects.requireNonNull(item, "item must not be null");
        String itemId = item.itemId();

        if (budget != null && budget.isExpired()) {
            return terminal(itemId, AgentTrace.ItemStatus.FAILED, null);
        }

        if (item.toolRule() != null) {
            return verifyToolItem(item, evidence, candidate, toolResult);
        }

        // Retrieval-only item: never attach an unexpected tool result.
        return verifyRetrievalItem(item, evidence, candidate);
    }

    /** Preserves explicit model terminal statuses (REFUSED / MISSING_PARAMS / INSUFFICIENT) from ItemResponseParser. */
    public AgentOutcome.ItemResult verifyParsed(AgentPlan.Item item, EvidenceContext evidence,
                                                ItemResponseParser.ParsedItemResponse parsed,
                                                ToolRegistry.ToolResult toolResult, RequestBudget budget) {
        Objects.requireNonNull(item, "item must not be null");
        String itemId = item.itemId();
        if (budget != null && budget.isExpired()) {
            return terminal(itemId, AgentTrace.ItemStatus.FAILED, null);
        }
        if (parsed != null && !itemId.equals(parsed.itemId())) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, null);
        }
        if (parsed != null && parsed.status() == AgentTrace.ItemStatus.REFUSED) {
            return terminal(itemId, AgentTrace.ItemStatus.REFUSED, null);
        }
        if (item.toolRule() != null && toolResult != null && toolResult.rule() == item.toolRule()
                && (toolResult.status() == ToolRegistry.Status.MISSING_PARAMS
                || (toolResult.status() == ToolRegistry.Status.INVALID_PARAMS && !toolResult.missingParams().isEmpty()))) {
            return terminal(itemId, AgentTrace.ItemStatus.MISSING_PARAMS, toolResult);
        }
        if (parsed == null) {
            return verify(item, evidence, (StructuredLegalAnswer) null, toolResult, budget);
        }
        return switch (parsed.status()) {
            case ANSWERED -> verify(item, evidence, parsed.answer(), toolResult, budget);
            case MISSING_PARAMS -> terminal(itemId, AgentTrace.ItemStatus.MISSING_PARAMS,
                    matchesRule(item, toolResult) ? toolResult : null);
            case INSUFFICIENT, FAILED -> terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT,
                    matchesRule(item, toolResult) ? toolResult : null);
            case REFUSED -> terminal(itemId, AgentTrace.ItemStatus.REFUSED, null);
        };
    }

    private AgentOutcome.ItemResult verifyToolItem(AgentPlan.Item item, EvidenceContext evidence,
                                                   StructuredLegalAnswer candidate,
                                                   ToolRegistry.ToolResult toolResult) {
        String itemId = item.itemId();
        if (!matchesRule(item, toolResult)) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, null);
        }
        return switch (toolResult.status()) {
            case MISSING_PARAMS -> terminal(itemId, AgentTrace.ItemStatus.MISSING_PARAMS, toolResult);
            case INVALID_PARAMS -> terminal(itemId,
                    toolResult.missingParams().isEmpty()
                            ? AgentTrace.ItemStatus.INSUFFICIENT
                            : AgentTrace.ItemStatus.MISSING_PARAMS,
                    toolResult);
            case UNSUPPORTED -> terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, toolResult);
            case CALCULATED -> verifyCalculatedToolItem(item, evidence, candidate, toolResult);
        };
    }

    private AgentOutcome.ItemResult verifyCalculatedToolItem(AgentPlan.Item item, EvidenceContext evidence,
                                                             StructuredLegalAnswer candidate,
                                                             ToolRegistry.ToolResult toolResult) {
        String itemId = item.itemId();
        if (!hasValidCalculatedPayload(toolResult) || candidate == null || evidence == null) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, toolResult);
        }
        DirectSupportCheck.Result support = directSupportCheck.check(
                item.redactedQuestion(), candidate, evidence, true);
        if (!support.supported()) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, toolResult);
        }
        if (containsConflictingToolValue(candidate, evidence, toolResult)) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, toolResult);
        }
        return new AgentOutcome.ItemResult(
                new AgentTrace.Item(itemId, AgentTrace.ItemStatus.ANSWERED, support.citationNos()),
                candidate,
                toolResult);
    }

    private AgentOutcome.ItemResult verifyRetrievalItem(AgentPlan.Item item, EvidenceContext evidence,
                                                        StructuredLegalAnswer candidate) {
        String itemId = item.itemId();
        if (candidate == null || evidence == null) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, null);
        }
        DirectSupportCheck.Result support = directSupportCheck.check(
                item.redactedQuestion(), candidate, evidence, false);
        if (!support.supported()) {
            return terminal(itemId, AgentTrace.ItemStatus.INSUFFICIENT, null);
        }
        return new AgentOutcome.ItemResult(
                new AgentTrace.Item(itemId, AgentTrace.ItemStatus.ANSWERED, support.citationNos()),
                candidate,
                null);
    }

    private boolean matchesRule(AgentPlan.Item item, ToolRegistry.ToolResult toolResult) {
        return toolResult != null && toolResult.rule() == item.toolRule();
    }

    private boolean hasValidCalculatedPayload(ToolRegistry.ToolResult toolResult) {
        return switch (toolResult.rule().tool()) {
            case CALC_DEADLINE -> toolResult.deadline() != null;
            case CALC_DOUBLE_WAGE, CALC_SEVERANCE -> toolResult.amount() != null || toolResult.months() != null;
        };
    }

    private boolean containsConflictingToolValue(StructuredLegalAnswer candidate, EvidenceContext evidence,
                                                 ToolRegistry.ToolResult toolResult) {
        String quotedEvidence = evidence.blocks().stream()
                .map(block -> block.hit().quote() == null ? "" : block.hit().quote())
                .reduce("", (a, b) -> a + "\n" + b);

        return switch (toolResult.rule().tool()) {
            case CALC_DOUBLE_WAGE, CALC_SEVERANCE -> hasConflictingMoneyOrMonths(candidate, quotedEvidence, toolResult);
            case CALC_DEADLINE -> hasConflictingDeadline(candidate, quotedEvidence, toolResult);
        };
    }

    private boolean hasConflictingMoneyOrMonths(StructuredLegalAnswer candidate, String quotedEvidence,
                                                ToolRegistry.ToolResult toolResult) {
        if (hasConflictingAmount(candidate.conclusionSummary(), toolResult.amount())) return true;
        if (hasConflictingMonths(candidate.conclusionSummary(), quotedEvidence, toolResult.months())) return true;
        for (StructuredLegalAnswer.Claim claim : candidate.claims()) {
            if (hasConflictingAmount(claim.claimText(), toolResult.amount())) return true;
            if (claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION
                    && hasConflictingMonths(claim.claimText(), quotedEvidence, toolResult.months())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasConflictingAmount(String text, BigDecimal expectedAmount) {
        Matcher matcher = YUAN_PATTERN.matcher(text);
        while (matcher.find()) {
            if (expectedAmount == null) return true;
            String intPart = matcher.group(1).replace(",", "");
            String fracPart = matcher.group(2) == null ? "" : matcher.group(2);
            boolean isWan = matcher.group(3) != null;
            try {
                BigDecimal found = new BigDecimal(intPart + fracPart);
                if (isWan) {
                    found = found.multiply(BigDecimal.valueOf(10_000));
                }
                if (found.compareTo(expectedAmount) != 0) return true;
            } catch (NumberFormatException ex) {
                return true;
            }
        }
        return false;
    }

    private boolean hasConflictingMonths(String text, String quotedEvidence, BigDecimal expectedMonths) {
        Matcher matcher = MONTHS_PATTERN.matcher(text);
        while (matcher.find()) {
            String rawMatch = matcher.group();
            String numeric = matcher.group(1);
            try {
                BigDecimal found = new BigDecimal(numeric);
                if (expectedMonths != null && found.compareTo(expectedMonths) == 0) {
                    continue;
                }
                if (!quotedEvidence.contains(rawMatch)) {
                    return true;
                }
            } catch (NumberFormatException ex) {
                return true;
            }
        }
        return false;
    }

    private boolean hasConflictingDeadline(StructuredLegalAnswer candidate, String quotedEvidence,
                                           ToolRegistry.ToolResult toolResult) {
        if (hasConflictingDate(candidate.conclusionSummary(), quotedEvidence, toolResult.deadline())) return true;
        for (StructuredLegalAnswer.Claim claim : candidate.claims()) {
            if (claim.claimType() == StructuredLegalAnswer.ClaimType.CONCLUSION
                    && hasConflictingDate(claim.claimText(), quotedEvidence, toolResult.deadline())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasConflictingDate(String text, String quotedEvidence, LocalDate expectedDeadline) {
        Matcher matcher = DATE_PATTERN.matcher(text);
        while (matcher.find()) {
            String rawMatch = matcher.group();
            try {
                LocalDate found = LocalDate.of(
                        Integer.parseInt(matcher.group(1)),
                        Integer.parseInt(matcher.group(2)),
                        Integer.parseInt(matcher.group(3)));
                if (expectedDeadline != null && found.equals(expectedDeadline)) {
                    continue;
                }
                if (!quotedEvidence.contains(rawMatch)) {
                    return true;
                }
            } catch (DateTimeException | NumberFormatException ex) {
                return true;
            }
        }
        return false;
    }

    private AgentOutcome.ItemResult terminal(String itemId, AgentTrace.ItemStatus status,
                                             ToolRegistry.ToolResult toolResult) {
        return new AgentOutcome.ItemResult(new AgentTrace.Item(itemId, status, List.of()), null, toolResult);
    }
}
