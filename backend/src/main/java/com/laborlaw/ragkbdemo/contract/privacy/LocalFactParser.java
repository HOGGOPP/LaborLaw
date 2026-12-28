package com.laborlaw.ragkbdemo.contract.privacy;

import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput.LocalFacts;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs exclusively in the privacy boundary. Ambiguous values must not drive numeric rules. */
final class LocalFactParser {
    private static final String HAN = "零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾佰仟萬";
    private static final String COUNT = "(?:\\d{1,3}|[" + HAN + "]{1,6})";
    private static final String LINK = "[ :：]*+(?:(?:约定为|为期|为|是|共计|共|计) *+)?";
    private static final Pattern DURATION = Pattern.compile(
            "(合同(?:期(?:限)?|有效期|履行期|(?= *为期))|固定期限|聘用?期(?:恰满)?|试用期(?:限)?|竞业(?:限制|禁止)(?:期限|期)?)"
                    + LINK + "(?:(半|" + COUNT + ") *年(?: *+(?:[又零] *+)?(" + COUNT + ") *个?月|半)?+"
                    + "|(" + COUNT + ") *个?月)(?! *[\\d日天至到~～-])");
    private static final Pattern UNLIMITED = Pattern.compile("无固定期限|不定期劳动合同");
    private static final Pattern FIXED_TERM = Pattern.compile("为期(" + COUNT + ")(年|个?月)的?固定期限(?:劳动)?合同");
    private static final Pattern INITIAL_TRIAL = Pattern.compile("(?:前|头)(" + COUNT + ")个?月(?:作为|为|是|按)试用期");
    private static final String DATE = "(\\d{4})[年./-](\\d{1,2})[月./-](\\d{1,2})日?";
    private static final Pattern DATE_RANGE = Pattern.compile(
            "合同(?:期限|有效期|期)?[ ：:]*+(?:自|从|为)? *" + DATE + " *+(?:起 *+)?[至到~～] *" + DATE + "(?!\\d)");
    static final String PAY = "月薪|(?:每?月)?(?:基本)?工资|薪资|薪酬|薪金|底薪|劳动报酬|报酬";
    static final String NUMBER = "(?:\\d{1,12}+(?:[,，]\\d{3}){0,3}+(?:\\.\\d{1,6}+)?+[万萬千仟kKwW]?+|["
            + HAN + "]{1,16}+)";
    private static final Pattern SALARY = Pattern.compile(
            "(试用期(?:间|内|的|阶段)?[ ，,：:]*)?(?<![日时周年天])(?:" + PAY + ")(?:标准|待遇)?"
                    + LINK + "(?:每月 *)?(?:税[前后] *)?(?:人民币|[¥￥])? *(" + NUMBER + ")"
                    + "(?![.,，]?\\d| *[%年月日号天倍折角分]| *+(?:[元圆圓] *+)?[至到~～-]| *元?/[天日时年])");

    private LocalFactParser() {}

    static LocalFacts parse(String text) {
        Set<Integer> term = new HashSet<>(), probation = new HashSet<>(), nonCompete = new HashSet<>();
        Matcher durations = DURATION.matcher(text);
        while (durations.find()) {
            String label = durations.group(1);
            String years = durations.group(2);
            int yearCount = years == null || "半".equals(years) ? 0 : number(years);
            int months = years == null ? number(durations.group(4))
                    : durations.group(3) != null ? number(durations.group(3))
                    : "半".equals(years) || durations.group().endsWith("年半") ? 6 : 0;
            Set<Integer> values = label.startsWith("试用") ? probation : label.startsWith("竞业") ? nonCompete : term;
            values.add(yearCount < 0 || months < 0 ? null : yearCount * 12 + months);
        }
        Matcher fixed = FIXED_TERM.matcher(text);
        while (fixed.find()) {
            int count = number(fixed.group(1));
            term.add(count < 0 ? null : count * ("年".equals(fixed.group(2)) ? 12 : 1));
        }
        Matcher trialPeriod = INITIAL_TRIAL.matcher(text);
        while (trialPeriod.find()) {
            int count = number(trialPeriod.group(1));
            probation.add(count < 0 ? null : count);
        }
        Matcher range = DATE_RANGE.matcher(text);
        while (range.find()) term.add(wholeMonths(range));
        Set<BigDecimal> monthly = new HashSet<>(), trial = new HashSet<>();
        Matcher salary = SALARY.matcher(text);
        while (salary.find()) {
            BigDecimal value = amount(salary.group(2));
            if (value != null) (salary.group(1) == null ? monthly : trial).add(value.stripTrailingZeros());
        }
        boolean unlimited = UNLIMITED.matcher(text).find();
        Boolean openEnded = null;
        if (unlimited && term.isEmpty()) openEnded = true;
        if (!unlimited && unique(term) != null) openEnded = false;
        return new LocalFacts(unlimited ? null : unique(term), openEnded, unique(probation), unique(nonCompete),
                unique(monthly), unique(trial));
    }

    // Both stated dates are inclusive. A partial month cannot be rounded for a probation limit.
    private static Integer wholeMonths(Matcher range) {
        try {
            LocalDate start = date(range, 1);
            LocalDate end = date(range, 4).plusDays(1);
            int months = (int) ChronoUnit.MONTHS.between(start, end);
            return months > 0 && start.plusMonths(months).equals(end) ? months : null;
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static LocalDate date(Matcher range, int offset) {
        return LocalDate.of(Integer.parseInt(range.group(offset)), Integer.parseInt(range.group(offset + 1)),
                Integer.parseInt(range.group(offset + 2)));
    }

    private static <T> T unique(Set<T> values) {
        return values.size() == 1 ? values.iterator().next() : null;
    }

    private static BigDecimal amount(String literal) {
        if (!Character.isDigit(literal.charAt(0))) {
            int n = number(literal);
            return n < 0 ? null : BigDecimal.valueOf(n);
        }
        String digits = literal.replace(",", "").replace("，", "");
        int scale = switch (digits.charAt(digits.length() - 1)) {
            case '万', '萬', 'w', 'W' -> 4;
            case '千', '仟', 'k', 'K' -> 3;
            default -> 0;
        };
        if (scale != 0) digits = digits.substring(0, digits.length() - 1);
        return new BigDecimal(digits).movePointRight(scale);
    }

    private static int number(String literal) {
        if (Character.isDigit(literal.charAt(0))) return Integer.parseInt(literal);
        int total = 0, section = 0, digit = 0, lastUnit = 10000;
        for (char c : literal.toCharArray()) {
            int n = "零一二三四五六七八九".indexOf(c);
            if (n < 0) n = "〇壹贰叁肆伍陆柒捌玖".indexOf(c);
            if (c == '两') n = 2;
            if (n >= 0) {
                if (digit != 0) return -1;
                digit = n;
                continue;
            }
            int unit = switch (c) {
                case '十', '拾' -> 10;
                case '百', '佰' -> 100;
                case '千', '仟' -> 1000;
                default -> 10000;
            };
            if (unit == 10000) {
                if (total != 0 || section + digit == 0) return -1;
                total = (section + digit) * unit;
                section = 0;
            } else {
                if (unit >= lastUnit || (digit == 0 && unit != 10)) return -1;
                section += Math.max(1, digit) * unit;
            }
            digit = 0;
            lastUnit = unit;
        }
        return total + section + digit;
    }
}
