package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

import static com.laborlaw.ragkbdemo.agent.tool.CalculationRules.rejected;

@Component
public final class DefaultToolRegistry implements ToolRegistry {
    @Override
    public ToolResult invoke(ToolInvocation invocation, RequestBudget budget) {
        // The frozen status set has no timeout. The caller can distinguish it via the shared budget.
        if (budget.isExpired()) return rejected(invocation.rule(), Status.UNSUPPORTED);

        ToolInputValidator.Input input;
        try {
            input = ToolInputValidator.parse(invocation);
        } catch (IllegalArgumentException invalid) {
            return rejected(invocation.rule(), Status.INVALID_PARAMS);
        }
        List<MissingParam> missing = MissingParamResolver.resolve(invocation);
        if (!missing.isEmpty()) {
            return new ToolResult(Status.MISSING_PARAMS, invocation.rule(), null, null, null, missing);
        }

        if (budget.isExpired()) return rejected(invocation.rule(), Status.UNSUPPORTED);
        return switch (invocation.tool()) {
            case CALC_DOUBLE_WAGE -> DoubleWageCalculator.calculate(input);
            case CALC_SEVERANCE -> SeveranceCalculator.calculate(invocation.rule(), input);
            case CALC_DEADLINE -> DeadlineCalculator.calculate(invocation.rule(), input.eventDate());
        };
    }

    /** A wire name may confirm the server-selected tool but can never select or override a rule. */
    public ToolResult invoke(String toolName, ToolInvocation invocation, RequestBudget budget) {
        if (!invocation.tool().name().toLowerCase(Locale.ROOT).equals(toolName)) {
            return rejected(invocation.rule(), Status.UNSUPPORTED);
        }
        return invoke(invocation, budget);
    }

    /** Internal only. Only result.missingParams() is eligible for the public trace. */
    public record DetailedResult(ToolResult result, CalculationRules rules) {}

    public DetailedResult invokeDetailed(ToolInvocation invocation, RequestBudget budget) {
        ToolResult result = invoke(invocation, budget);
        return new DetailedResult(result, CalculationRules.forRule(result.rule()));
    }
}
