package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.MissingParam.Key;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolInvocation;

import java.util.List;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.*;

/** Resolve presence only. Values are validated separately and never copied into cards. */
public final class MissingParamResolver {
    private MissingParamResolver() {}

    public static List<MissingParam> resolve(ToolInvocation invocation) {
        List<Key> required = switch (invocation.tool()) {
            case CALC_DOUBLE_WAGE -> wageAndDuration(invocation, UNPAID_MONTHS);
            case CALC_SEVERANCE -> wageAndDuration(invocation, SERVICE_MONTHS);
            // Both injury rules already identify the applicant.
            case CALC_DEADLINE -> List.of(EVENT_DATE);
        };
        return required.stream()
                .filter(key -> !invocation.params().containsKey(key))
                .map(key -> new MissingParam(invocation.itemId(), invocation.tool(), key, true))
                .toList();
    }

    private static List<Key> wageAndDuration(ToolInvocation invocation, Key monthKey) {
        return invocation.params().containsKey(START_DATE) || invocation.params().containsKey(END_DATE)
                ? List.of(MONTHLY_WAGE, START_DATE, END_DATE)
                : List.of(MONTHLY_WAGE, monthKey);
    }
}
