package com.laborlaw.ragkbdemo.agent.api;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Only the listed national rules are executable. No regional bases or holiday adjustment. */
@FunctionalInterface
public interface ToolRegistry {
    ToolResult invoke(ToolInvocation invocation, RequestBudget budget);

    enum Tool {
        @JsonProperty("calc_double_wage") CALC_DOUBLE_WAGE,
        @JsonProperty("calc_severance") CALC_SEVERANCE,
        @JsonProperty("calc_deadline") CALC_DEADLINE
    }

    enum Rule {
        ART_82_DIFFERENCE_1_TO_11_MONTHS(Tool.CALC_DOUBLE_WAGE),
        ART_47_N(Tool.CALC_SEVERANCE),
        N_PLUS_ONE(Tool.CALC_SEVERANCE),
        ART_87_2N(Tool.CALC_SEVERANCE),
        INJURY_EMPLOYER_30_DAYS(Tool.CALC_DEADLINE),
        INJURY_INDIVIDUAL_ONE_YEAR(Tool.CALC_DEADLINE),
        LABOR_ARBITRATION_ONE_YEAR(Tool.CALC_DEADLINE);

        private final Tool tool;

        Rule(Tool tool) { this.tool = tool; }
        public Tool tool() { return tool; }
    }

    record ToolInvocation(String itemId, Rule rule, Map<MissingParam.Key, String> params) {
        public ToolInvocation {
            AgentTrace.checkItemId(itemId);
            Objects.requireNonNull(rule, "rule");
            params = Map.copyOf(params);
        }

        public Tool tool() { return rule.tool(); }

        @Override
        public String toString() { return "ToolInvocation[rule=" + rule + "]"; }
    }

    enum Status { CALCULATED, MISSING_PARAMS, INVALID_PARAMS, UNSUPPORTED }

    /** Internal result. Only missing parameter descriptors may be projected into a trace. */
    record ToolResult(Status status, Rule rule, BigDecimal amount, BigDecimal months,
                      LocalDate deadline, List<MissingParam> missingParams) {
        public ToolResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(rule, "rule");
            missingParams = List.copyOf(missingParams);
        }

        @Override
        public String toString() { return "ToolResult[status=" + status + ", rule=" + rule + "]"; }
    }
}
