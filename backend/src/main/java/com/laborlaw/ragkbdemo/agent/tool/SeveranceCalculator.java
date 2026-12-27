package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import com.laborlaw.ragkbdemo.agent.tool.ToolInputValidator.Input;

import java.math.BigDecimal;

final class SeveranceCalculator {
    private static final BigDecimal HALF_MONTH = new BigDecimal("0.5");

    private SeveranceCalculator() {}

    static ToolResult calculate(Rule rule, Input input) {
        int service = input.completeMonths();
        int remainder = service % 12;
        BigDecimal n = BigDecimal.valueOf(service / 12);
        if (remainder >= 6) {
            n = n.add(BigDecimal.ONE);
        } else if (remainder > 0 || service == 0 || input.hasExtraDays(service)) {
            // Zero completed months denotes employment shorter than one month.
            n = n.add(HALF_MONTH);
        }
        BigDecimal payableMonths = switch (rule) {
            case ART_47_N -> n;
            case N_PLUS_ONE -> n.add(BigDecimal.ONE);
            case ART_87_2N -> n.multiply(BigDecimal.valueOf(2));
            default -> throw new IllegalArgumentException("expected severance rule");
        };
        return CalculationRules.money(rule, input.wage(), payableMonths);
    }
}
