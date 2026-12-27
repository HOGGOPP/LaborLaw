package com.laborlaw.ragkbdemo.agent.api;

/** Called only after the existing policy check and the server-side enablement gate. */
@FunctionalInterface
public interface AgentRouter {
    AgentTrace.Route route(String redactedQuestion, RequestBudget budget);
}
