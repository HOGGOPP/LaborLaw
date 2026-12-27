package com.laborlaw.ragkbdemo.agent.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Public projection only. Never attach questions, prompts, tool inputs/outputs or provider diagnostics. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AgentTrace(
        int version, Route route, boolean partial, List<Step> steps, List<Item> items,
        @JsonProperty("missing_params") List<MissingParam> missingParams) {
    public static final int VERSION = 1;
    private static final Pattern ITEM_ID = Pattern.compile("(?:i|q|item[-_]?)[1-9][0-9]{0,2}");

    public AgentTrace(Route route, boolean partial, List<Step> steps, List<Item> items,
                      List<MissingParam> missingParams) {
        this(VERSION, route, partial, steps, items, missingParams);
    }

    public AgentTrace {
        if (version != VERSION) throw new IllegalArgumentException("unsupported agent trace version");
        Objects.requireNonNull(route, "route");
        steps = List.copyOf(steps);
        items = List.copyOf(items);
        missingParams = missingParams == null ? List.of() : List.copyOf(missingParams);
    }

    /** Resolve against the public answer's citation numbers, never chunk IDs or retrieval ranks. */
    public void validateCitations(List<Integer> publicCitationNos) {
        Set<Integer> available = Set.copyOf(publicCitationNos);
        for (Item item : items) {
            if (!available.containsAll(item.citationNos())) {
                throw new IllegalArgumentException("trace references a non-public citation");
            }
        }
    }

    public enum Route { FAST_PATH, AGENT }
    public enum StepType { ROUTE, PLAN, RETRIEVE, TOOL, VERIFY, GENERATE, FALLBACK }
    public enum ItemStatus { ANSWERED, INSUFFICIENT, MISSING_PARAMS, REFUSED, FAILED }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Step(StepType type, @JsonProperty("item_id") String itemId, ToolRegistry.Tool tool,
                       @JsonProperty("hit_count") Integer hitCount, @JsonProperty("elapsed_ms") long elapsedMs) {
        public Step {
            Objects.requireNonNull(type, "type");
            if (itemId != null) checkItemId(itemId);
            if ((hitCount != null && hitCount < 0) || elapsedMs < 0) {
                throw new IllegalArgumentException("negative step metric");
            }
        }
    }

    public record Item(@JsonProperty("item_id") String itemId, ItemStatus status,
                       @JsonProperty("citation_nos") List<Integer> citationNos) {
        public Item {
            checkItemId(itemId);
            Objects.requireNonNull(status, "status");
            citationNos = List.copyOf(citationNos);
            if (citationNos.stream().anyMatch(no -> no <= 0)) {
                throw new IllegalArgumentException("citation numbers must be positive");
            }
        }
    }

    static void checkItemId(String id) {
        if (id == null || !ITEM_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("expected a server-assigned item ID");
        }
    }
}
