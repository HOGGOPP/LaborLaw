package com.laborlaw.ragkbdemo.contract.risk;

import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrieval;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level.LOW;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level.MISSING;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.UNVERIFIED;

/** Only these short, server-owned queries may reach embedding or Elasticsearch. */
record ReviewItem(int ordinal, ContractClause clause, MandatoryKey missing, Topic topic) {
    static final double MIN_CONFIDENCE = .8;

    enum Topic {
        PROBATION_LIMIT(1, "劳动合同法第十九条 试用期期限上限", "请核对合同期限、用工类型与试用期时长。"),
        PENALTY(1, "劳动合同法第二十五条 劳动者承担违约金", "请核对违约金触发条件、服务期和竞业限制约定。"),
        NON_COMPETE_LIMIT(1, "劳动合同法第二十四条 竞业限制期限", "请补充离职后竞业限制期限、适用人员和保密义务。"),
        NON_COMPETE_SCOPE(1, "劳动合同法第二十四条 竞业限制的人员限于 负有保密义务", "请核对岗位职责及实际接触商业秘密的情况。"),
        NON_COMPETE_COMPENSATION(1, "劳动合同法第二十三条 劳动争议司法解释（一）第三十六条 竞业限制 经济补偿",
                "请核对竞业限制适用人员、限制范围及离职后按月经济补偿约定。"),
        TERMINATION(1, "劳动合同法第三十七条 劳动者解除劳动合同", "请核对解除主体、事由及通知条件。"),
        WORK_INJURY(1, "工伤保险条例 劳动合同法 工伤 责任", "请核对工伤保险参保情况及工伤待遇法定责任。"),
        SOCIAL_INSURANCE_WAIVER(1, "劳动争议司法解释（二）第十九条 无需缴纳社会保险费 约定无效", "请核对参保约定、缴费记录及适用的司法解释。"),
        SOCIAL_INSURANCE_PAYMENT(1, "社会保险法第六十条 用人单位按时足额缴纳社会保险费", "请核对参保登记和按时足额缴费记录。"),
        LABOR_PROTECTION(1, "劳动合同法第三十二条 劳动安全 防护", "请补充岗位危害与防护措施。"),
        LABOR_RELATIONSHIP(1, "劳动争议司法解释（一）第三十二条 停薪留职 内退 劳动关系",
                "请结合人员身份、是否达法定退休年龄及实际用工情况核对双方关系。"),
        PAY_TERMS(2, "劳动合同法第十八条 劳动报酬约定不明确", "请补充薪酬附件、计薪规则和适用的当地最低工资标准。"),
        PROBATION_PAY(3, "劳动合同法第二十条 试用期工资 最低工资标准", "请核对同岗位工资、合同工资和用人单位所在地当期最低工资标准。"),
        WORKING_HOURS(2, "劳动合同法第三十一条 加班费 强迫加班", "请核对工时制度、审批记录及加班安排。"),
        LEAVE(2, "劳动法第四十五条 带薪年休假", "请核对连续工作时间和休假记录。"),
        TRAINING(2, "劳动合同法第二十二条 专项培训 服务期", "请补充专项培训协议、实际费用和服务期。"),
        TERM(3, "劳动合同法第十二条 劳动合同期限类型", "请补充合同期限类型与起止日期。"),
        WORK_CONTENT(2, "劳动合同法第三十五条 变更工作内容 协商一致", "请补充岗位约定与变更协商记录。"),
        WORK_LOCATION(2, "劳动合同法第三十五条 变更工作地点 协商一致", "请核对约定的工作地点及协商变更记录。"),
        DISPUTE_RESOLUTION(2, "劳动争议调解仲裁法第五条 申请仲裁", "请补充争议类型及解决程序。"),
        CONFIDENTIALITY(3, "劳动合同法第二十三条 商业秘密 保密", "请核对涉密事项和保密义务范围。"),
        REQUIRED(4, "劳动合同法第十七条 劳动合同应当具备以下条款", "请核对完整合同、补充协议和必备事项。"),
        OTHER(5, "劳动合同法第二十六条 排除劳动者权利", "请补充约定背景及直接适用的法律依据。");

        final int priority;
        final String query;
        final String followUp;

        Topic(int priority, String query, String followUp) {
            this.priority = priority;
            this.query = query;
            this.followUp = followUp;
        }

        boolean isLowPriorityBoilerplate() {
            return this == REQUIRED || this == OTHER;
        }

        static Topic from(ContractClause c) {
            String text = c.redactedExcerpt();
            return switch (c.category()) {
                case PARTIES -> REQUIRED;
                case PROBATION, REMUNERATION -> {
                    if (text.matches("(?s).*试用期(?:间|内)?(?:的)?(?:月?工资|薪资|薪酬|待遇|月薪).*")) yield PROBATION_PAY;
                    yield c.category() == ContractClause.Category.PROBATION ? PROBATION_LIMIT : PAY_TERMS;
                }
                case SOCIAL_INSURANCE -> {
                    if (text.contains("工伤")) yield WORK_INJURY;
                    yield text.matches(".*(?:无需缴|不(?:再)?缴|免缴|放弃|免除|不参保|替代参保).*")
                            ? SOCIAL_INSURANCE_WAIVER : SOCIAL_INSURANCE_PAYMENT;
                }
                case LABOR_PROTECTION -> text.contains("工伤") || text.contains("停工留薪") ? WORK_INJURY : LABOR_PROTECTION;
                case NON_COMPETE -> {
                    if (text.matches(".*(?:无保密义务|未(?:曾|知悉、)?接触|从未接触|不负有保密义务).*")) yield NON_COMPETE_SCOPE;
                    if (text.matches(".*(?:补偿|无偿).*") && !text.matches(".*(?:按月|每月).{0,10}(?:给予|支付)(?:经济)?补偿.*"))
                        yield NON_COMPETE_COMPENSATION;
                    yield NON_COMPETE_LIMIT;
                }
                case DISPUTE_RESOLUTION, OTHER -> {
                    if (text.matches("(?s).*(?:停薪留职|内退|下岗|退休|养老保险待遇|劳务关系|劳动关系|第三十二条).*")) {
                        yield LABOR_RELATIONSHIP;
                    }
                    yield c.category() == ContractClause.Category.DISPUTE_RESOLUTION ? DISPUTE_RESOLUTION : OTHER;
                }
                default -> valueOf(c.category().name());
            };
        }
    }

    static List<ReviewItem> plan(ClauseExtractionResult extraction) {
        var items = new ArrayList<ReviewItem>();
        for (var c : extraction.clauses()) items.add(new ReviewItem(items.size(), c, null, Topic.from(c)));
        for (var key : extraction.missingCandidates()) items.add(new ReviewItem(items.size(), null, key, Topic.REQUIRED));
        return List.copyOf(items);
    }

    RagRetrievalRequest query(LocalDate date) {
        return new RagRetrievalRequest(queryText(), ContractRetrieval.TOP_K, .55, "CN", date);
    }

    // Only server-owned strings go to retrieval. Distinguish sub-issues which have different statutory tests.
    String queryText() {
        String text = clause == null ? "" : clause.redactedExcerpt();
        return switch (topic) {
            case PENALTY -> text.contains("服务期") || text.contains("培训费")
                    ? "劳动合同法第二十二条 违反服务期约定 违约金不得超过培训费用" : topic.query;
            case PAY_TERMS -> text.contains("支付") || text.contains("发放")
                    ? "劳动合同法第三十条 按时足额支付劳动报酬 劳动法第五十条 货币按月支付" : topic.query;
            case LABOR_PROTECTION -> text.contains("防护用品")
                    ? "劳动法第五十四条 劳动安全卫生条件 必要的劳动防护用品" : topic.query;
            case WORK_INJURY -> text.contains("工伤保险费") ? "工伤保险条例第十条 职工个人不缴纳工伤保险费"
                    : text.contains("停工留薪") ? "工伤保险条例第三十三条 停工留薪期 原工资福利待遇不变" : topic.query;
            case TERMINATION -> text.contains("协商一致") ? "劳动合同法第三十六条 协商一致解除劳动合同"
                    : text.contains("试用") && !text.contains("提前") ? "劳动合同法第二十一条 试用期用人单位解除劳动合同说明理由"
                    : topic.query;
            default -> topic.query;
        };
    }

    String issueId() { return "i" + (ordinal + 1); }
    String clauseId() { return clause == null ? null : clause.clauseId(); }
    String ruleId() { return missing == null ? topic.name() : "MISSING_" + missing; }

    ContractReviewIssue pending(ReasonCode code) {
        String reason = switch (code) {
            case TIMEOUT -> "本项核验超时。";
            case QUERY_LIMIT -> "本次查询次数已达上限，本项尚未核实。";
            case RETRIEVAL_FAILED -> "本项法律依据检索未完成。";
            case GENERATION_FAILED, INVALID_OUTPUT -> "未取得可用的审查结果。";
            case LOW_CONFIDENCE, NO_CLAUSES -> "条款提取信息不足。";
            case INVALID_VERSION, AMBIGUOUS_PROVISION, REPEALED_PROVISION -> "未取得效力和适用范围均可确认的条文。";
            default -> "现有事实或直接适用的依据不足，暂无法确认。";
        };
        // Package A requires a non-null placeholder and ties null clauseId to MISSING.
        // Only VERIFIED findings carry a meaningful level.
        return new ContractReviewIssue(issueId(), clauseId(), ruleId(), missing == null ? LOW : MISSING,
                UNVERIFIED, reason, List.of(), topic.followUp, code);
    }
}
