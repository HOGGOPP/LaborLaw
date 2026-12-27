package com.laborlaw.ragkbdemo.agent.api;

import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;

/** Resolve item support against trusted evidence and, when used, the deterministic tool result. */
@FunctionalInterface
public interface ItemVerifier {
    AgentOutcome.ItemResult verify(AgentPlan.Item item, EvidenceContext evidence, StructuredLegalAnswer candidate,
                                   ToolRegistry.ToolResult toolResult, RequestBudget budget);
}
