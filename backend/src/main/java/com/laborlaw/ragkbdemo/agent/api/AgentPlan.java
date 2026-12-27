package com.laborlaw.ragkbdemo.agent.api;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Ordered DAG of redacted subquestions. A null tool rule means retrieval only. */
public record AgentPlan(List<Item> items) {
    public AgentPlan {
        items = List.copyOf(items);
        if (items.isEmpty()) throw new IllegalArgumentException("plan requires at least one item");
        Set<String> prior = new HashSet<>();
        for (Item item : items) {
            if (!prior.containsAll(item.dependsOn()) || !prior.add(item.itemId())) {
                throw new IllegalArgumentException("items must be unique and follow their dependencies");
            }
        }
    }

    public record Item(String itemId, String redactedQuestion, List<String> dependsOn,
                       ToolRegistry.Rule toolRule) {
        public Item {
            AgentTrace.checkItemId(itemId);
            if (redactedQuestion == null || redactedQuestion.isBlank()) {
                throw new IllegalArgumentException("redactedQuestion must not be blank");
            }
            dependsOn = List.copyOf(dependsOn);
        }
    }
}
