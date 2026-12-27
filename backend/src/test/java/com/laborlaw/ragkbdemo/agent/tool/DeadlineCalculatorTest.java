package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam;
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

import java.time.Duration;
import java.time.LocalDate;
import java.time.Period;
import java.util.Map;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.APPLICANT;
import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.EVENT_DATE;
import static com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeadlineCalculatorTest {
    @Test
    void generalPeriodLookupDoesNotInventAnEventDate() {
        assertThat(DeadlineCalculator.generalPeriod(INJURY_EMPLOYER_30_DAYS)).isEqualTo(Period.ofDays(30));
        assertThat(DeadlineCalculator.generalPeriod(INJURY_INDIVIDUAL_ONE_YEAR)).isEqualTo(Period.ofYears(1));
        assertThat(DeadlineCalculator.generalPeriod(LABOR_ARBITRATION_ONE_YEAR)).isEqualTo(Period.ofYears(1));
        assertThatThrownBy(() -> DeadlineCalculator.generalPeriod(ART_47_N))
                .isInstanceOf(IllegalArgumentException.class);
        var result = invoke(INJURY_EMPLOYER_30_DAYS, Map.of(APPLICANT, "EMPLOYER"));
        assertThat(result.status()).isEqualTo(Status.MISSING_PARAMS);
        assertThat(result.deadline()).isNull();
        assertThat(result.missingParams()).containsExactly(
                new MissingParam("i1", INJURY_EMPLOYER_30_DAYS.tool(), EVENT_DATE, true));
    }

    @ParameterizedTest
    @CsvSource({"INJURY_EMPLOYER_30_DAYS,2024-01-31,2024-03-01",
            "INJURY_EMPLOYER_30_DAYS,2024-02-29,2024-03-30",
            "INJURY_INDIVIDUAL_ONE_YEAR,2024-02-29,2025-02-28",
            "LABOR_ARBITRATION_ONE_YEAR,2023-03-01,2024-03-01",
            "LABOR_ARBITRATION_ONE_YEAR,2024-10-01,2025-10-01"})
    void usesCalendarDaysAndYearsWithoutWeekendOrHolidayShifts(Rule rule, String event, String expected) {
        var result = invoke(rule, Map.of(EVENT_DATE, event));
        assertThat(result.status()).isEqualTo(Status.CALCULATED);
        assertThat(result.deadline()).isEqualTo(LocalDate.parse(expected));
        assertThat(result.months()).isNull();
        assertThat(result.amount()).isNull();
        assertThat(CalculationRules.forRule(rule).notice()).contains("未叠加法定节假日顺延，建议预留提前量");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "2023-02-29", "2024-04-31", "2024-2-09", "2024/02/01", "2024-02-01Z",
            "2024-01-01 ", "0000-01-01", "+10000-01-01", "9999-12-31"})
    void rejectsInvalidCalendarDatesAndOutOfRangeResults(String event) {
        assertThat(invoke(LABOR_ARBITRATION_ONE_YEAR, Map.of(EVENT_DATE, event)).status())
                .isEqualTo(Status.INVALID_PARAMS);
    }

    @Test
    void applicantCanConfirmButNeverOverrideTheRule() {
        var individual = Map.of(EVENT_DATE, "2024-01-01", APPLICANT, "INDIVIDUAL");
        assertThat(invoke(INJURY_INDIVIDUAL_ONE_YEAR, individual).status()).isEqualTo(Status.CALCULATED);
        assertThat(invoke(INJURY_EMPLOYER_30_DAYS, individual).status()).isEqualTo(Status.INVALID_PARAMS);
        assertThat(invoke(LABOR_ARBITRATION_ONE_YEAR, individual).status()).isEqualTo(Status.INVALID_PARAMS);
        assertThat(invoke(INJURY_EMPLOYER_30_DAYS, Map.of(APPLICANT, "employer")).status())
                .isEqualTo(Status.INVALID_PARAMS);
    }

    private ToolResult invoke(Rule rule, Map<Key, String> params) {
        return new DefaultToolRegistry().invoke(new ToolInvocation("i1", rule, params),
                RequestBudget.start(Duration.ofSeconds(5)));
    }
}
