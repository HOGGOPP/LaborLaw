package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Policy refusals are terminal, including for otherwise invalid proposals. */
public final class PlanValidator {
    private final AgentProperties properties;
    private final QaQuestionPolicy policy;

    public PlanValidator(AgentProperties properties, QaQuestionPolicy policy) {
        this.properties = Objects.requireNonNull(properties);
        this.policy = Objects.requireNonNull(policy);
    }

    public static final class Refused extends RuntimeException {
        public Refused() { super("PROHIBITED_ASSISTANCE"); }
    }

    /** Untrusted JSON projection. RETRIEVE may be followed by one named tool and its exact rule. */
    public record Proposal(String itemId, String action, String redactedQuestion, List<String> dependsOn,
                           String tool, String rule) { }

    int limit() {
        return properties.getMaxRetrievalSteps();
    }

    void checkQuestion(String question) {
        if (question != null && policy.evaluate(question) == QaQuestionPolicy.Decision.REFUSE) {
            throw new Refused();
        }
    }

    public AgentPlan validate(AgentPlan plan) {
        // AgentPlan already guarantees unique IDs, nonblank questions and topological order.
        for (AgentPlan.Item item : plan.items()) checkQuestion(item.redactedQuestion());
        checkSize(plan.items().size());
        for (AgentPlan.Item item : plan.items()) checkLength(item.redactedQuestion());
        return plan;
    }

    public AgentPlan fromModel(List<Proposal> proposals) {
        if (proposals == null) throw new IllegalArgumentException("missing proposals");
        for (Proposal proposal : proposals) {
            if (proposal != null) checkQuestion(proposal.redactedQuestion());
        }
        checkSize(proposals.size());
        return new AgentPlan(proposals.stream().map(this::convert).toList());
    }

    private void checkSize(int size) {
        if (size < 1 || size > limit()) throw new IllegalArgumentException("invalid retrieval count");
    }

    private void checkLength(String question) {
        if (question == null || question.isBlank() || question.length() > 2000) {
            throw new IllegalArgumentException("invalid subquestion");
        }
    }

    private AgentPlan.Item convert(Proposal proposal) {
        if (proposal == null || !"RETRIEVE".equals(proposal.action()) || proposal.dependsOn() == null
                || proposal.dependsOn().size() >= limit() || proposal.dependsOn().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("invalid retrieval step");
        }
        checkLength(proposal.redactedQuestion());
        Rule rule = null;
        if (proposal.tool() != null || proposal.rule() != null) {
            if (proposal.rule() == null) throw new IllegalArgumentException("missing tool rule");
            rule = Rule.valueOf(proposal.rule());
            if (!rule.tool().name().toLowerCase(Locale.ROOT).equals(proposal.tool())) {
                throw new IllegalArgumentException("tool and rule do not match");
            }
        }
        return new AgentPlan.Item(proposal.itemId(), proposal.redactedQuestion(), proposal.dependsOn(), rule);
    }
}
