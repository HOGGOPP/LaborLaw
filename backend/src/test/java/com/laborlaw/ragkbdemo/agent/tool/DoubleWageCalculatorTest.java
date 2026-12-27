package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam.Key;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolInvocation;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.*;
import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS;
import static org.assertj.core.api.Assertions.assertThat;

class DoubleWageCalculatorTest {
    private final DefaultToolRegistry registry = new DefaultToolRegistry();

    @ParameterizedTest
    @CsvSource({"1, 6000.25", "3, 18000.75", "11, 66002.75"})
    void explicitMonthsAlreadyExcludeTheGracePeriodAndOnlyOneExtraWageIsDue(String months, String expected) {
        var call = new ToolInvocation("i1", ART_82_DIFFERENCE_1_TO_11_MONTHS,
                Map.of(MONTHLY_WAGE, "6000.25", UNPAID_MONTHS, months));
        var calculation = registry.invokeDetailed(call, RequestBudget.start(Duration.ofSeconds(5)));
        assertThat(calculation.result().status()).isEqualTo(Status.CALCULATED);
        assertThat(calculation.result().amount()).isEqualTo(new BigDecimal(expected));
        assertThat(calculation.result().months()).isEqualByComparingTo(months);
        assertThat(calculation.result().deadline()).isNull();
        assertThat(calculation.result().missingParams()).isEmpty();
        assertThat(calculation.rules().formula()).contains("一倍差额", "二倍总额");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0", "12", "1.5", "1e1", " 2", "十一", "2147483648"})
    void explicitMonthCountIsNeverSilentlyClamped(String months) {
        assertThat(invoke(Map.of(MONTHLY_WAGE, "4000", UNPAID_MONTHS, months)).status())
                .isEqualTo(Status.INVALID_PARAMS);
    }

    @ParameterizedTest
    @CsvSource({"2024-01-01,2024-02-29,1", "2024-01-01,2024-03-31,2", "2024-01-31,2024-03-30,1",
            "2024-02-29,2025-02-27,11", "2023-09-01,2025-06-01,11"})
    void inclusiveUnsignedEmploymentIntervalExcludesFirstMonthAndStopsAtOneYear(String start, String end,
                                                                                int months) {
        var result = invoke(Map.of(MONTHLY_WAGE, "1000", START_DATE, start, END_DATE, end));
        assertThat(result.status()).isEqualTo(Status.CALCULATED);
        assertThat(result.months()).isEqualByComparingTo(BigDecimal.valueOf(months));
        assertThat(result.amount()).isEqualTo(BigDecimal.valueOf(1000L * months).setScale(2));
    }

    @Test
    void rejectsReversedDatesGracePeriodAndMixedRepresentations() {
        assertThat(invoke(Map.of(MONTHLY_WAGE, "1000", START_DATE, "2024-02-01", END_DATE, "2024-01-31"))
                .status()).isEqualTo(Status.INVALID_PARAMS);
        assertThat(invoke(Map.of(MONTHLY_WAGE, "1000", START_DATE, "2024-01-01", END_DATE, "2024-01-31"))
                .status()).isEqualTo(Status.INVALID_PARAMS);
        assertThat(invoke(Map.of(MONTHLY_WAGE, "1000", START_DATE, "2024-01-01", END_DATE, "2024-03-31",
                UNPAID_MONTHS, "9")).status()).isEqualTo(Status.INVALID_PARAMS);
    }

    @Test
    void cannotEstimateActualWorkdaysForAPartialMonth() {
        var result = invoke(Map.of(MONTHLY_WAGE, "5000", START_DATE, "2024-01-01", END_DATE, "2024-03-15"));
        assertThat(result.status()).isEqualTo(Status.UNSUPPORTED);
        assertThat(result.amount()).isNull();
        assertThat(result.months()).isNull();
    }

    private ToolResult invoke(Map<Key, String> params) {
        return registry.invoke(new ToolInvocation("i1", ART_82_DIFFERENCE_1_TO_11_MONTHS, params),
                RequestBudget.start(Duration.ofSeconds(5)));
    }
}
