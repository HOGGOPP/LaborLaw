package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import com.laborlaw.ragkbdemo.agent.tool.ToolInputValidator.Input;

import java.math.BigDecimal;

import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS;

final class DoubleWageCalculator {
    private DoubleWageCalculator() {}

    static ToolResult calculate(Input input) {
        int months = input.completeMonths();
        if (input.months() == null) {
            // Only the employment interval includes the first month. Explicit months are net.
            if (!input.endExclusive().isAfter(input.start().plusMonths(1))) {
                return CalculationRules.rejected(ART_82_DIFFERENCE_1_TO_11_MONTHS, Status.INVALID_PARAMS);
            }
            if (months < 12 && input.hasExtraDays(months)) {
                // No actual workday count in v1. Never round a partial month up or down.
                return CalculationRules.rejected(ART_82_DIFFERENCE_1_TO_11_MONTHS, Status.UNSUPPORTED);
            }
            months = Math.min(11, months - 1);
        }
        return CalculationRules.money(ART_82_DIFFERENCE_1_TO_11_MONTHS, input.wage(), BigDecimal.valueOf(months));
    }
}
