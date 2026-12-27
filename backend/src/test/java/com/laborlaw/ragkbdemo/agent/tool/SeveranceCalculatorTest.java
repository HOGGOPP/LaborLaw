package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam.Key;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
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
import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.*;
import static org.assertj.core.api.Assertions.assertThat;

class SeveranceCalculatorTest {
    @ParameterizedTest
    @CsvSource({"0,0.5", "1,0.5", "5,0.5", "6,1", "11,1", "12,1", "13,1.5", "17,1.5", "18,2", "24,2"})
    void countsCompleteYearsThenAppliesSixMonthThreshold(String service, String expected) {
        var result = invoke(ART_47_N, Map.of(MONTHLY_WAGE, "3000", SERVICE_MONTHS, service));
        assertThat(result.status()).isEqualTo(Status.CALCULATED);
        assertThat(result.months()).isEqualByComparingTo(expected);
        assertThat(result.amount()).isEqualTo(new BigDecimal("3000").multiply(new BigDecimal(expected)).setScale(2));
    }

    @ParameterizedTest
    @CsvSource({"ART_47_N,1.5,12000.02", "N_PLUS_ONE,2.5,20000.03", "ART_87_2N,3,24000.03"})
    void appliesMultiplierBeforeRoundingOnceToCents(Rule rule, String months, String expected) {
        var result = invoke(rule, Map.of(MONTHLY_WAGE, "8000.01", SERVICE_MONTHS, "17"));
        assertThat(result.months()).isEqualByComparingTo(months);
        assertThat(result.amount()).isEqualTo(new BigDecimal(expected));
        assertThat(CalculationRules.forRule(rule).notice()).contains("未应用地方年度三倍社平封顶，如需精确封顶请补充");
    }

    @Test
    void noUnconditionalTwelveYearCapOrInventedCityAverage() {
        var result = invoke(ART_47_N, Map.of(MONTHLY_WAGE, "100000", SERVICE_MONTHS, "186"));
        assertThat(result.amount()).isEqualTo(new BigDecimal("1600000.00"));
        assertThat(CalculationRules.forRule(N_PLUS_ONE).applicability()).contains("上月工资");
    }

    @ParameterizedTest
    @CsvSource({"2024-01-01,2024-01-01,0.5", "2024-01-01,2024-06-29,0.5", "2024-01-01,2024-06-30,1",
            "2024-01-01,2024-12-31,1", "2024-01-01,2025-01-01,1.5", "2024-02-29,2025-02-27,1",
            "2024-08-31,2025-02-27,1", "2024-02-29,2025-08-27,1.5", "2024-02-29,2025-08-28,2"})
    void usesCalendarAnniversariesAndKeepsResidualDays(String start, String end, String expected) {
        var result = invoke(ART_47_N, Map.of(MONTHLY_WAGE, "5000", START_DATE, start, END_DATE, end));
        assertThat(result.months()).isEqualByComparingTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "1.0", "1e5", "2147483647", "999999999999999999"})
    void rejectsOutOfRangeAndNonIntegralService(String service) {
        assertThat(invoke(ART_47_N, Map.of(MONTHLY_WAGE, "100", SERVICE_MONTHS, service)).status())
                .isEqualTo(Status.INVALID_PARAMS);
    }

    private ToolResult invoke(Rule rule, Map<Key, String> params) {
        return new DefaultToolRegistry().invoke(new ToolInvocation("i1", rule, params),
                RequestBudget.start(Duration.ofSeconds(5)));
    }
}
