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
        REQUIRED("劳动合同法第十七条 劳动合同应当具备以下条款", "请核对完整合同、补充协议和必备事项。"),
        TERM("劳动合同法第十二条 劳动合同期限类型", "请补充合同期限类型与起止日期。"),
        PROBATION_LIMIT("劳动合同法第十九条 试用期期限上限", "请核对合同期限、用工类型与试用期时长。"),
        PROBATION_PAY("劳动合同法第二十条 试用期工资 最低工资标准", "请核对同岗位工资、合同工资和用人单位所在地当期最低工资标准。"),
        WORK_CONTENT("劳动合同法第三十五条 变更工作内容 协商一致", "请补充岗位约定与变更协商记录。"),
        WORK_LOCATION("劳动合同法第三十五条 变更工作地点 协商一致", "请核对约定的工作地点及协商变更记录。"),
        WORKING_HOURS("劳动合同法第三十一条 加班费 强迫加班", "请核对工时制度、审批记录及加班安排。"),
        LEAVE("劳动法第四十五条 带薪年休假", "请核对连续工作时间和休假记录。"),
        PAY_TERMS("劳动合同法第十八条 劳动报酬约定不明确", "请补充薪酬附件、计薪规则和适用的当地最低工资标准。"),
        SOCIAL_INSURANCE_WAIVER("劳动争议司法解释（二）第十九条 无需缴纳社会保险费 约定无效", "请核对参保约定、缴费记录及适用的司法解释。"),
        LABOR_PROTECTION("劳动合同法第三十二条 劳动安全 防护", "请补充岗位危害与防护措施。"),
        TRAINING("劳动合同法第二十二条 专项培训 服务期", "请补充专项培训协议、实际费用和服务期。"),
        CONFIDENTIALITY("劳动合同法第二十三条 商业秘密 保密", "请核对涉密事项和保密义务范围。"),
        NON_COMPETE_LIMIT("劳动合同法第二十四条 竞业限制期限", "请补充离职后竞业限制期限、适用人员和保密义务。"),
        PENALTY("劳动合同法第二十五条 劳动者承担违约金", "请核对违约金触发条件、服务期和竞业限制约定。"),
        TERMINATION("劳动合同法第三十七条 劳动者解除劳动合同", "请核对解除主体、事由及通知条件。"),
        DISPUTE_RESOLUTION("劳动争议调解仲裁法第五条 申请仲裁", "请补充争议类型及解决程序。"),
        OTHER("劳动合同法第二十六条 排除劳动者权利", "请补充约定背景及直接适用的法律依据。");

        final String query;
        final String followUp;

        Topic(String query, String followUp) {
            this.query = query;
            this.followUp = followUp;
        }

        static Topic from(ContractClause c) {
            String text = c.redactedExcerpt();
            return switch (c.category()) {
                case PARTIES -> REQUIRED;
                case PROBATION, REMUNERATION -> {
                    if (text.matches("(?s).*试用期(?:间|内)?(?:的)?(?:工资|薪资|薪酬|待遇|月薪).*")) yield PROBATION_PAY;
                    yield c.category() == ContractClause.Category.PROBATION ? PROBATION_LIMIT : PAY_TERMS;
                }
                case SOCIAL_INSURANCE -> SOCIAL_INSURANCE_WAIVER;
                case NON_COMPETE -> NON_COMPETE_LIMIT;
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
        return new RagRetrievalRequest(topic.query, ContractRetrieval.TOP_K, .55, "CN", date);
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
