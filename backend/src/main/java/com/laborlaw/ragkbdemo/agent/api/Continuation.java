package com.laborlaw.ragkbdemo.agent.api;

import java.util.Map;

/** Request-only values. The service must authorize the parent and check its outstanding keys before use. */
public record Continuation(String parentAnswerId, String itemId, Map<MissingParam.Key, String> params) {
    public Continuation {
        if (parentAnswerId == null || !parentAnswerId.matches("[0-9A-HJKMNP-TV-Z]{26}")) {
            throw new IllegalArgumentException("expected a public parent answer ID");
        }
        AgentTrace.checkItemId(itemId);
        if (params == null || params.isEmpty()) throw new IllegalArgumentException("params must not be empty");
        params = Map.copyOf(params);
        if (params.values().stream().anyMatch(value -> value.isBlank() || value.length() > 64)) {
            throw new IllegalArgumentException("invalid continuation value");
        }
    }

    @Override
    public String toString() { return "Continuation[redacted]"; }
}
