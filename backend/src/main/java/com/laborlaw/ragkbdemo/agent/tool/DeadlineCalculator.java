package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;

import java.time.LocalDate;
import java.time.Period;
import java.util.List;

public final class DeadlineCalculator {
    private DeadlineCalculator() {}

    /** General statutory period only. A concrete deadline always requires an event date. */
    public static Period generalPeriod(Rule rule) {
        return switch (rule) {
            case INJURY_EMPLOYER_30_DAYS -> Period.ofDays(30);
            case INJURY_INDIVIDUAL_ONE_YEAR, LABOR_ARBITRATION_ONE_YEAR -> Period.ofYears(1);
            default -> throw new IllegalArgumentException("expected deadline rule");
        };
    }

    static ToolResult calculate(Rule rule, LocalDate eventDate) {
        LocalDate deadline = eventDate.plus(generalPeriod(rule));
        if (deadline.getYear() > 9999) {
            return CalculationRules.rejected(rule, Status.INVALID_PARAMS);
        }
        return new ToolResult(Status.CALCULATED, rule, null, null, deadline, List.of());
    }
}
