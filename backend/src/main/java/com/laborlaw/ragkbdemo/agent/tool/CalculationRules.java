package com.laborlaw.ragkbdemo.agent.tool;

import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Status;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.ToolResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Versioned, input-free instructions for interpreting an internal ToolResult. */
public record CalculationRules(int version, Rule rule, String applicability, String formula, String notice) {
    private static final int VERSION = 1;
    private static final String N_FORMULA =
            "按工作起止日（含首尾）或明确的工作月数计算N。每满一年计1个月，余期满6个月计1个月，"
                    + "有余期但不足6个月计0.5个月。工作月数为0表示已工作但未满1个月。";
    private static final String CAP_NOTICE =
            "未应用地方年度三倍社平封顶，如需精确封顶请补充当地上年度职工月平均工资并核对补偿年限上限。";
    private static final String DATE_NOTICE = "未叠加法定节假日顺延，建议预留提前量。周末亦未顺延。";
    private static final String INJURY_EVENT = "以事故伤害发生日或职业病诊断、鉴定日为起算日期。";

    public static CalculationRules forRule(Rule rule) {
        return switch (rule) {
            case ART_82_DIFFERENCE_1_TO_11_MONTHS -> new CalculationRules(VERSION, rule,
                    "《劳动合同法》第82条，用工超过1个月未签书面合同，限首年内，已支付正常工资且各月工资基数相同。",
                    "按用工首日至未签末日（含）扣除首月，最多计11个月。直接提供的差额月数已扣除首月。"
                            + "二倍总额＝月工资×差额月数×2，返回的一倍差额＝月工资×差额月数。",
                    "仅计算整月，零头月份需另核实际工作日。");
            case ART_47_N -> new CalculationRules(VERSION, rule,
                    "《劳动合同法》第47条，适用经济补偿，月工资为解除或终止前的法定平均工资基数。",
                    N_FORMULA + "经济补偿＝月工资×N。", CAP_NOTICE);
            case N_PLUS_ONE -> new CalculationRules(VERSION, rule,
                    "《劳动合同法》第40、47条，适用代通知金且上月工资与经济补偿月工资基数相同。",
                    N_FORMULA + "经济补偿及代通知金合计＝月工资×（N＋1）。", CAP_NOTICE);
            case ART_87_2N -> new CalculationRules(VERSION, rule,
                    "《劳动合同法》第47、87条，违法解除或终止且适用赔偿金，月工资为经济补偿工资基数。",
                    N_FORMULA + "赔偿金＝月工资×2N。", CAP_NOTICE);
            case INJURY_EMPLOYER_30_DAYS -> new CalculationRules(VERSION, rule,
                    "《工伤保险条例》第17条，用人单位申请工伤认定，未获延长时限。" + INJURY_EVENT,
                    "截止日＝起算日期加30个自然日。", DATE_NOTICE);
            case INJURY_INDIVIDUAL_ONE_YEAR -> new CalculationRules(VERSION, rule,
                    "《工伤保险条例》第17条，单位未按规定申请，工伤职工、近亲属或工会申请。" + INJURY_EVENT,
                    "截止日＝起算日期加1年，不另加单位申报期。", DATE_NOTICE);
            case LABOR_ARBITRATION_ONE_YEAR -> new CalculationRules(VERSION, rule,
                    "《劳动争议调解仲裁法》第27条，一般仲裁时效，从知道或应当知道权利受侵害之日起算。"
                            + "不处理时效中止、中断或劳动关系存续期间欠薪等特殊情形。",
                    "截止日＝起算日期加1年。", DATE_NOTICE);
        };
    }

    static ToolResult money(Rule rule, BigDecimal wage, BigDecimal months) {
        BigDecimal amount = wage.multiply(months).setScale(2, RoundingMode.HALF_UP);
        return new ToolResult(Status.CALCULATED, rule, amount, months, null, List.of());
    }

    static ToolResult rejected(Rule rule, Status status) {
        return new ToolResult(status, rule, null, null, null, List.of());
    }
}
