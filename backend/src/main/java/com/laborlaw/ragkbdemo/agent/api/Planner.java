package com.laborlaw.ragkbdemo.agent.api;

@FunctionalInterface
public interface Planner {
    AgentPlan plan(String redactedQuestion, RequestBudget budget);
}
