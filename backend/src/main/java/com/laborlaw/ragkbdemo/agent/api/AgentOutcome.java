package com.laborlaw.ragkbdemo.agent.api;

import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Internal execution result. Only agentTrace may cross the public trace/persistence boundary. */
public record AgentOutcome(AgentPlan plan, List<ItemResult> items, Completion completion,
                           AgentTrace agentTrace, QaAskDiagnostic diagnostic, FallbackReason fallbackReason) {
    public AgentOutcome {
        items = List.copyOf(items);
    }

    public enum FallbackReason { PLAN_INVALID, LIMIT_EXCEEDED, BUDGET_EXHAUSTED, TOOL_UNSUPPORTED, VERIFICATION_FAILED }

    public record ItemResult(AgentTrace.Item item, StructuredLegalAnswer answer, ToolRegistry.ToolResult toolResult) {
        public ItemResult {
            Objects.requireNonNull(item, "item");
        }
    }

    /** Inputs for the existing completion transaction, present only for a verified answer. */
    public record Completion(StructuredLegalAnswer answer, EvidenceContext evidence,
                             ChatGenerationResponse generation, Duration elapsed) {
        public Completion {
            Objects.requireNonNull(answer, "answer");
            Objects.requireNonNull(evidence, "evidence");
            Objects.requireNonNull(generation, "generation");
            Objects.requireNonNull(elapsed, "elapsed");
        }
    }
}
