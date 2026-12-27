package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.MissingParam.Key;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolInvocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.*;
import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MissingParamResolverTest {
    @Test
    void requestsOneDurationRepresentationInStableOrder() {
        var call = new ToolInvocation("q2", ART_47_N, Map.of());
        List<MissingParam> missing = MissingParamResolver.resolve(call);
        assertThat(missing).containsExactly(new MissingParam("q2", call.tool(), MONTHLY_WAGE, true),
                new MissingParam("q2", call.tool(), SERVICE_MONTHS, true));
        assertThatThrownBy(() -> missing.clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(keys(ART_82_DIFFERENCE_1_TO_11_MONTHS, Map.of())).containsExactly(MONTHLY_WAGE, UNPAID_MONTHS);
        assertThat(keys(ART_87_2N, Map.of(SERVICE_MONTHS, "7"))).containsExactly(MONTHLY_WAGE);
        assertThat(keys(N_PLUS_ONE, Map.of(MONTHLY_WAGE, "9000"))).containsExactly(SERVICE_MONTHS);
    }

    @Test
    void completesAStartedIntervalWithoutRequestingAnAlternativeMonthCount() {
        assertThat(keys(ART_82_DIFFERENCE_1_TO_11_MONTHS, Map.of(START_DATE, "2024-01-01")))
                .containsExactly(MONTHLY_WAGE, END_DATE);
        assertThat(keys(ART_47_N, Map.of(END_DATE, "2024-03-31", MONTHLY_WAGE, "9300")))
                .containsExactly(START_DATE);
        assertThat(keys(ART_82_DIFFERENCE_1_TO_11_MONTHS,
                Map.of(START_DATE, "2024-01-01", END_DATE, "2024-03-31", MONTHLY_WAGE, "9300"))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = Rule.class, names = {"INJURY_EMPLOYER_30_DAYS", "INJURY_INDIVIDUAL_ONE_YEAR",
            "LABOR_ARBITRATION_ONE_YEAR"})
    void datedDeadlineNeedsOnlyTheEventBecauseTheRuleIdentifiesTheApplicant(Rule rule) {
        assertThat(keys(rule, Map.of())).containsExactly(EVENT_DATE);
        assertThat(keys(rule, Map.of(EVENT_DATE, "2024-02-29"))).isEmpty();
    }

    private List<Key> keys(Rule rule, Map<Key, String> params) {
        return MissingParamResolver.resolve(new ToolInvocation("i1", rule, params)).stream()
                .map(MissingParam::key).toList();
    }
}
