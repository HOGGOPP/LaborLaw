package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.MissingParam.Key;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolInvocation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.agent.api.MissingParam.Key.*;

/** Strict wire grammar, including for non-continuation calls. No trimming or coercion. */
final class ToolInputValidator {
    private static final Pattern MONEY = Pattern.compile("[0-9]+(?:\\.[0-9]{1,2})?");
    private static final Pattern INTEGER = Pattern.compile("[0-9]{1,6}");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    // Technical bound from the supported calendar (0001..9999), not a local compensation cap.
    private static final int MAX_SERVICE_MONTHS = 9999 * 12;

    private ToolInputValidator() {}

    static Input parse(ToolInvocation invocation) {
        Map<Key, String> params = invocation.params();
        Set<Key> allowed = switch (invocation.rule()) {
            case ART_82_DIFFERENCE_1_TO_11_MONTHS -> Set.of(MONTHLY_WAGE, UNPAID_MONTHS, START_DATE, END_DATE);
            case ART_47_N, N_PLUS_ONE, ART_87_2N -> Set.of(MONTHLY_WAGE, SERVICE_MONTHS, START_DATE, END_DATE);
            case INJURY_EMPLOYER_30_DAYS, INJURY_INDIVIDUAL_ONE_YEAR -> Set.of(EVENT_DATE, APPLICANT);
            case LABOR_ARBITRATION_ONE_YEAR -> Set.of(EVENT_DATE);
        };
        for (Map.Entry<?, ?> entry : params.entrySet()) {
            require(entry.getKey() instanceof Key key && allowed.contains(key)
                    && entry.getValue() instanceof String value && value.length() <= 64 && !value.isBlank());
        }
        if (params.containsKey(APPLICANT)) {
            String expected = invocation.rule() == Rule.INJURY_EMPLOYER_30_DAYS ? "EMPLOYER" : "INDIVIDUAL";
            require(expected.equals(params.get(APPLICANT)));
        }

        BigDecimal wage = null;
        if (params.containsKey(MONTHLY_WAGE)) {
            String value = params.get(MONTHLY_WAGE);
            require(MONEY.matcher(value).matches());
            wage = new BigDecimal(value);
            require(wage.signum() > 0);
        }

        LocalDate start = date(params.get(START_DATE));
        LocalDate end = date(params.get(END_DATE));
        require(start == null || end == null || !end.isBefore(start));
        boolean unpaid = params.containsKey(UNPAID_MONTHS);
        String count = params.get(unpaid ? UNPAID_MONTHS : SERVICE_MONTHS);
        Integer months = null;
        if (count != null) {
            require(start == null && end == null && INTEGER.matcher(count).matches());
            months = Integer.valueOf(count);
            require(unpaid ? months >= 1 && months <= 11 : months <= MAX_SERVICE_MONTHS);
        }
        // User inputs include both the first and the last day of employment.
        return new Input(wage, months, start, end == null ? null : end.plusDays(1), date(params.get(EVENT_DATE)));
    }

    private static LocalDate date(String value) {
        if (value == null) return null;
        require(DATE.matcher(value).matches() && !value.startsWith("0000"));
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ignored) {
            throw new IllegalArgumentException("invalid calendar date");
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("invalid tool parameter");
    }

    record Input(BigDecimal wage, Integer months, LocalDate start, LocalDate endExclusive, LocalDate eventDate) {
        // Anchor anniversaries to the original date. Repeated plusMonths(1) drifts after February.
        int completeMonths() {
            if (months != null) return months;
            int span = (int) ChronoUnit.MONTHS.between(YearMonth.from(start), YearMonth.from(endExclusive));
            return start.plusMonths(span).isAfter(endExclusive) ? span - 1 : span;
        }

        boolean hasExtraDays(int completeMonths) {
            return months == null && endExclusive.isAfter(start.plusMonths(completeMonths));
        }

        @Override
        public String toString() { return "Input[redacted]"; }
    }
}
