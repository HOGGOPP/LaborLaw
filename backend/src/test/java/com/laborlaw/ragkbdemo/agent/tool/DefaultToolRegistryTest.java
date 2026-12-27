package com.laborlaw.ragkbdemo.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolInvocation;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.*;
import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class DefaultToolRegistryTest {
    private final DefaultToolRegistry registry = new DefaultToolRegistry();

    private static RequestBudget budget() {
        return RequestBudget.start(Duration.ofSeconds(5));
    }

    @ParameterizedTest
    @EnumSource(Rule.class)
    void everyFrozenRuleHasInstructionsAndNoDefaults(Rule rule) {
        var calculation = registry.invokeDetailed(new ToolInvocation("i1", rule, Map.of()), budget());
        assertThat(calculation.result().status()).isEqualTo(Status.MISSING_PARAMS);
        assertThat(calculation.result().rule()).isEqualTo(rule);
        assertThat(calculation.rules().version()).isEqualTo(1);
        assertThat(calculation.rules().rule()).isEqualTo(rule);
        assertThat(calculation.rules().applicability()).isNotBlank();
        assertThat(calculation.rules().formula()).isNotBlank();
        assertThat(calculation.rules().notice()).isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "calc_unknown", "CALC_DOUBLE_WAGE", "calc_double_wage ", "calc_severance"})
    void rejectsUnknownAndMismatchedToolNames(String name) {
        var call = new ToolInvocation("i1", ART_82_DIFFERENCE_1_TO_11_MONTHS,
                Map.of(MONTHLY_WAGE, "5000", UNPAID_MONTHS, "2"));
        assertThat(registry.invoke(name, call, budget()))
                .isEqualTo(new ToolResult(Status.UNSUPPORTED, call.rule(), null, null, null, List.of()));
        assertThat(registry.invoke("calc_double_wage", call, budget()).status()).isEqualTo(Status.CALCULATED);
    }

    @Test
    void expiredSharedBudgetSkipsBothParsingAndCalculation() {
        var budget = RequestBudget.start(Duration.ofNanos(1));
        await().pollDelay(Duration.ZERO).atMost(Duration.ofSeconds(1)).until(budget::isExpired);
        var invalid = new ToolInvocation("i1", ART_47_N, Map.of(SERVICE_MONTHS, "-1"));
        var valid = new ToolInvocation("i2", ART_47_N, Map.of(SERVICE_MONTHS, "24", MONTHLY_WAGE, "4000"));
        assertThat(registry.invoke(invalid, budget).status()).isEqualTo(Status.UNSUPPORTED);
        var result = registry.invoke(valid, budget);
        assertThat(result.status()).isEqualTo(Status.UNSUPPORTED);
        assertThat(result.amount()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "0", "0.00", "-10", "+12", "1.234", "1.", ".5", "1e9", "NaN",
            "Infinity", "1,000", "123元", " 42", "４２", "12345678901234567890123456789012345678901234567890123456789012345"})
    void invalidWageTakesPrecedenceOverMissingMonths(String wage) {
        var call = new ToolInvocation("i1", ART_47_N, Map.of(MONTHLY_WAGE, wage));
        var result = registry.invoke(call, budget());
        assertThat(result.status()).isEqualTo(Status.INVALID_PARAMS);
        assertThat(result.missingParams()).isEmpty();
        assertThat(result.amount()).isNull();
    }

    @Test
    void rejectsUnrelatedKeysEvenWhenAllRequiredFieldsAreValid() {
        var call = new ToolInvocation("i1", ART_47_N, Map.of(MONTHLY_WAGE, "1", SERVICE_MONTHS, "1",
                EVENT_DATE, "2024-01-01"));
        assertThat(registry.invoke(call, budget()).status()).isEqualTo(Status.INVALID_PARAMS);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rejectsUntypedMapEntriesWithoutCoercingThem() {
        Map wrongKey = Map.of("service_months", "6");
        Map wrongType = Map.of(SERVICE_MONTHS, 6);
        assertThat(registry.invoke(new ToolInvocation("i1", ART_47_N, wrongKey), budget()).status())
                .isEqualTo(Status.INVALID_PARAMS);
        assertThat(registry.invoke(new ToolInvocation("i1", ART_47_N, wrongType), budget()).status())
                .isEqualTo(Status.INVALID_PARAMS);
    }

    @Test
    void recalculationAcceptsTheExactOutstandingKeyAndRetainsNoState() {
        var call = new ToolInvocation("i2", ART_82_DIFFERENCE_1_TO_11_MONTHS, Map.of(MONTHLY_WAGE, "87654.32"));
        var initial = registry.invoke(call, budget());
        var key = initial.missingParams().get(0).key();
        var continuation = new Continuation("01K10000000000000000000000", call.itemId(), Map.of(key, "3"));
        var combined = new EnumMap<>(call.params());
        combined.putAll(continuation.params());
        var completed = registry.invokeDetailed(new ToolInvocation(continuation.itemId(), call.rule(), combined), budget());
        assertThat(completed.result().amount()).isEqualByComparingTo("262962.96");
        assertThat(completed.result().missingParams()).isEmpty();
        assertThat(completed.toString()).doesNotContain("87654", "262962");
        assertThat(registry.invoke(call, budget())).isEqualTo(initial);
    }

    @Test
    void onlyClosedCatalogueCardsMayBeProjected() throws Exception {
        var call = new ToolInvocation("i2", ART_82_DIFFERENCE_1_TO_11_MONTHS, Map.of(MONTHLY_WAGE, "87654.32"));
        var calculation = registry.invokeDetailed(call, budget());
        var result = calculation.result();
        assertThat(result.missingParams()).containsExactly(new MissingParam("i2", call.tool(), UNPAID_MONTHS, true));
        var json = new ObjectMapper().writeValueAsString(result.missingParams());
        assertThat(json).contains("\"item_id\":\"i2\"", "\"tool\":\"calc_double_wage\"", "\"key\":\"unpaid_months\"")
                .doesNotContain("87654", "monthly_wage", "amount");
        assertThat(calculation.toString()).doesNotContain("87654");
        assertThat(ToolInputValidator.parse(call).toString()).doesNotContain("87654");
    }
}
