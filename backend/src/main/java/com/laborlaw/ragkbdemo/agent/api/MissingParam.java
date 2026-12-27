package com.laborlaw.ragkbdemo.agent.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Card metadata is derived from a closed catalogue, including on history deserialization. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MissingParam(@JsonProperty("item_id") String itemId, ToolRegistry.Tool tool,
                           Key key, boolean required) {
    public MissingParam {
        AgentTrace.checkItemId(itemId);
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(key, "key");
    }

    public enum Key {
        MONTHLY_WAGE("decimal", "月工资", "money"),
        UNPAID_MONTHS("integer", "差额月数", "months"),
        SERVICE_MONTHS("integer", "工作月数", "months"),
        START_DATE("date", "开始日期", "yyyy-MM-dd"),
        END_DATE("date", "结束日期", "yyyy-MM-dd"),
        EVENT_DATE("date", "起算日期", "yyyy-MM-dd"),
        APPLICANT("enum", "申请主体", "single");

        private final String type;
        private final String label;
        private final String format;

        Key(String type, String label, String format) {
            this.type = type;
            this.label = label;
            this.format = format;
        }

        @JsonValue
        public String wireName() { return name().toLowerCase(Locale.ROOT); }
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String type() { return key.type; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String label() { return key.label; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public String format() { return key.format; }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public Map<String, Integer> constraints() {
        return switch (key) {
            case MONTHLY_WAGE -> Map.of("min", 0, "scale", 2);
            case UNPAID_MONTHS -> Map.of("min", 1, "max", 11);
            case SERVICE_MONTHS -> Map.of("min", 0);
            default -> null;
        };
    }

    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public List<String> options() {
        return key == Key.APPLICANT ? List.of("EMPLOYER", "INDIVIDUAL") : null;
    }
}
