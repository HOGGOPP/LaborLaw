package com.laborlaw.ragkbdemo.contract.audit;

import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Independent clause-to-law checks. Never use the draft reason, suggestion or source label
 * as proof of a relationship. Public explanations come from these local templates.
 */
enum DirectSupport {
    PARTIES("合同主体", "用人单位的名称|劳动者的姓名|身份证件", "核对双方名称、身份和住所。"),
    TERM("合同期限", "劳动合同期限|固定期限|完成一定工作任务", "核对期限类型、起止条件和续订安排。"),
    PROBATION("试用期", "试用期", "核对合同期限、试用期上限及是否重复约定。"),
    PROBATION_PAY("试用期工资", "试用期.{0,20}(?:工资|薪资|月薪|报酬)", "对照约定工资、同岗位标准和当地最低工资复核。"),
    WORK("工作内容", "工作内容|工作任务|工作岗位", "明确工作岗位、职责与调整条件。"),
    LOCATION("工作地点", "工作地点|工作场所", "明确工作地点及变更条件。"),
    HOURS("工时", "工作时间|工时|加班|延长工作", "核对工时制度、加班安排及报酬。"),
    LEAVE("休息休假", "休息|休假|假日|年假", "明确休息日和休假安排。"),
    PAY("劳动报酬", "工资|劳动报酬|加班费|奖金", "明确报酬计算方式、支付周期和条件。"),
    INSURANCE("社会保险", "社会保险|社会保险费|社保", "明确双方依法参保、缴费的义务。"),
    PROTECTION("劳动保护", "劳动保护|劳动条件|职业危害|劳动安全|工伤|违章指挥|强令冒险作业", "明确劳动保护和职业危害防护措施。"),
    TRAINING("培训服务期", "培训|服务期", "核对专项培训费用、服务期和违约责任。"),
    CONFIDENTIALITY("保密义务", "保密|商业秘密", "界定保密事项、期限和责任范围。"),
    NON_COMPETE("竞业限制", "竞业限制|竞业禁止", "核对适用人员、限制范围、期限及经济补偿。"),
    PENALTY("违约金", "违约金", "核对违约金的适用情形和计算依据。"),
    TERMINATION("合同解除或终止", "解除|终止|经济补偿|赔偿金", "核对解除条件、通知程序及补偿安排。"),
    DISPUTE("争议处理", "争议|仲裁|管辖|诉讼", "核对争议处理程序和受理机构。"),
    RELATION("用工关系", "劳动关系|劳务关系|用工争议", "结合人员身份和实际用工情况核对双方关系。");

    // An isolated keyword (or a list of headings) cannot substantiate a substantive risk or pass.
    private static final Pattern OPERATIVE = Pattern.compile(
            "应当|不得|必须|可以|只能|视为|有权|无效|禁止|不成立|不超过|不低于|不予|予以|承担|认定|适用|实行|支付|限于|享受|分为|重新协商");

    final String subject;
    final String suggestion;
    private final Pattern anchor;

    DirectSupport(String subject, String pattern, String suggestion) {
        this.subject = subject;
        this.anchor = Pattern.compile(pattern);
        this.suggestion = suggestion;
    }

    static DirectSupport forClause(ContractClause clause, String rule) {
        DirectSupport category = switch (clause.category()) {
            case PARTIES -> PARTIES;
            case TERM -> TERM;
            case PROBATION -> PROBATION;
            case WORK_CONTENT -> WORK;
            case WORK_LOCATION -> LOCATION;
            case WORKING_HOURS -> HOURS;
            case LEAVE -> LEAVE;
            case REMUNERATION -> PAY;
            case SOCIAL_INSURANCE -> INSURANCE;
            case LABOR_PROTECTION -> PROTECTION;
            case TRAINING -> TRAINING;
            case CONFIDENTIALITY -> CONFIDENTIALITY;
            case NON_COMPETE -> NON_COMPETE;
            case PENALTY -> PENALTY;
            case TERMINATION -> TERMINATION;
            case DISPUTE_RESOLUTION -> DISPUTE;
            case OTHER -> null;
        };
        DirectSupport requested = forRule(rule.toUpperCase(Locale.ROOT));
        if (requested == null) {
            if (category != null) return category;
            return RELATION.anchor.matcher(clause.redactedExcerpt()).find() ? RELATION : null;
        }
        if (requested == category || requested.anchor.matcher(clause.redactedExcerpt()).find()) return requested;
        return null;
    }

    private static DirectSupport forRule(String rule) {
        if (rule.contains("PROBATION")) {
            return rule.contains("WAGE") || rule.contains("PAY") || rule.contains("SALARY") ? PROBATION_PAY : PROBATION;
        }
        if (rule.contains("NON_COMPET") || rule.contains("NONCOMPET")) return NON_COMPETE;
        if (rule.contains("SOCIAL_INSURANCE") || rule.contains("SOCIAL_SECURITY")) return INSURANCE;
        if (rule.contains("TRAINING") || rule.contains("SERVICE_PERIOD")) return TRAINING;
        if (rule.contains("PENALTY") || rule.contains("LIQUIDATED_DAMAGE")) return PENALTY;
        if (rule.contains("OVERTIME") || rule.contains("WORKING_HOURS")) return HOURS;
        if (rule.contains("TERMINATION") || rule.contains("DISMISSAL")) return TERMINATION;
        if (rule.contains("WAGE") || rule.contains("SALARY") || rule.contains("REMUNERATION")) return PAY;
        if (rule.contains("WORK_INJURY")) return PROTECTION;
        if (rule.contains("RELATIONSHIP") || rule.contains("LABOR_RELATION")) return RELATION;
        return switch (rule) {
            case "WORK_CONTENT" -> WORK;
            case "WORK_LOCATION" -> LOCATION;
            case "LABOR_PROTECTION" -> PROTECTION;
            case "LEAVE" -> LEAVE;
            case "TERM" -> TERM;
            case "CONFIDENTIALITY" -> CONFIDENTIALITY;
            case "PAY_TERMS" -> PAY;
            case "DISPUTE_RESOLUTION" -> DISPUTE;
            default -> null;
        };
    }

    boolean supports(String rule, ContractReviewCitation citation, String text) {
        rule = rule.toUpperCase(Locale.ROOT);
        String quote = citation.quote();
        // Article 35 addresses changing contract terms generally. Its text need not name a particular term.
        if (this == WORK || this == LOCATION) {
            return contractLaw(citation, 35) && quote.contains("协商一致") && quote.contains("变更劳动合同约定的内容");
        }
        if (!anchor.matcher(quote).find() || !OPERATIVE.matcher(quote).find()) return false;
        if (this == PROBATION && (rule.contains("LIMIT") || rule.contains("DURATION"))) {
            if (!contractLaw(citation, 19)) return false;
            if (text.matches(".*(?:只|仅|单独)约定试用期.*")) return quote.contains("试用期不成立");
            if (text.matches(".*(?:已履行|已约定|曾约定).{0,12}试用期.{0,18}(?:再|又|重新)试用.*"))
                return quote.contains("只能约定一次试用期");
            return quote.contains("不得超过") || quote.contains("不得约定试用期");
        }
        if (this == PROBATION_PAY) return contractLaw(citation, 20) && quote.contains("不得低于");
        if (this == INSURANCE && rule.contains("WAIVER")) {
            return LegalProvisions.SECOND.equals(LegalProvisions.title(citation.sourceTitle()))
                    && LegalProvisions.article(citation.articleNo()) == 19
                    && quote.contains("无需缴纳社会保险费") && quote.contains("无效");
        }
        if (this == INSURANCE && rule.contains("PAYMENT")) {
            return "中华人民共和国社会保险法".equals(LegalProvisions.title(citation.sourceTitle()))
                    && LegalProvisions.article(citation.articleNo()) == 60 && quote.contains("按时足额缴纳社会保险费");
        }
        if (this == NON_COMPETE && rule.contains("SCOPE")) {
            return contractLaw(citation, 24) && quote.contains("竞业限制的人员限于");
        }
        if (this == NON_COMPETE && rule.contains("COMPENSATION")) {
            return contractLaw(citation, 23) && quote.contains("按月给予劳动者经济补偿");
        }
        if (this == NON_COMPETE && (rule.contains("LIMIT") || rule.contains("DURATION"))) {
            return contractLaw(citation, 24) && (quote.contains("不得超过") || quote.contains("不超过"));
        }
        if (this == PENALTY) {
            return text.contains("服务期") || text.contains("培训费")
                    ? contractLaw(citation, 22) && quote.contains("违约金的数额不得超过")
                    : contractLaw(citation, 25) && quote.contains("不得与劳动者约定由劳动者承担违约金");
        }
        if (this == PAY && rule.equals("PAY_TERMS")) {
            return contractLaw(citation, 18) && quote.contains("重新协商")
                    || contractLaw(citation, 30) && quote.contains("及时足额支付劳动报酬")
                    || "中华人民共和国劳动法".equals(LegalProvisions.title(citation.sourceTitle()))
                    && LegalProvisions.article(citation.articleNo()) == 50 && quote.contains("货币形式按月支付");
        }
        return true;
    }

    private static boolean contractLaw(ContractReviewCitation citation, int article) {
        return "中华人民共和国劳动合同法".equals(LegalProvisions.title(citation.sourceTitle()))
                && LegalProvisions.article(citation.articleNo()) == article;
    }

    static String mandatorySubject(MandatoryKey key) {
        return switch (key) {
            case EMPLOYER -> "用人单位的名称";
            case EMPLOYEE -> "劳动者的姓名";
            case TERM -> "劳动合同期限";
            case WORK_CONTENT_AND_LOCATION -> "工作内容和工作地点";
            case HOURS_AND_LEAVE -> "工作时间和休息休假";
            case REMUNERATION -> "劳动报酬";
            case SOCIAL_INSURANCE -> "社会保险";
            case LABOR_PROTECTION -> "劳动保护";
            case OTHER_REQUIRED -> "法律、法规规定应当纳入劳动合同的其他事项";
        };
    }

    /** A missing candidate is only a hypothesis. Check even spans that the extractor did not tag. */
    static boolean alreadyPresent(MandatoryKey key, Collection<ContractClause> clauses) {
        if (key == MandatoryKey.WORK_CONTENT_AND_LOCATION) {
            boolean hasContent = false, hasLocation = false;
            for (ContractClause clause : clauses) {
                String text = clause.redactedExcerpt();
                if (clause.category() == ContractClause.Category.WORK_CONTENT
                        || text.contains("工作内容") || text.contains("岗位") || text.contains("职责")) hasContent = true;
                if (clause.category() == ContractClause.Category.WORK_LOCATION
                        || text.contains("工作地点") || text.contains("工作场所") || text.contains("办公地")) hasLocation = true;
                if (hasContent && hasLocation) return true;
            }
            return false;
        }
        if (key == MandatoryKey.HOURS_AND_LEAVE) {
            boolean hasHours = false, hasLeave = false;
            for (ContractClause clause : clauses) {
                String text = clause.redactedExcerpt();
                if (clause.category() == ContractClause.Category.WORKING_HOURS
                        || text.contains("工作时间") || text.contains("工时")) hasHours = true;
                if (clause.category() == ContractClause.Category.LEAVE
                        || text.contains("休息休假") || text.contains("休假") || text.contains("年假")
                        || text.contains("双休") || text.contains("节假日")) hasLeave = true;
                if (hasHours && hasLeave) return true;
            }
            return false;
        }
        for (ContractClause clause : clauses) {
            if (key == clause.mandatoryKey() || clause.redactedExcerpt().contains(mandatorySubject(key))) return true;
            boolean related = switch (clause.category()) {
                case SOCIAL_INSURANCE -> key == MandatoryKey.SOCIAL_INSURANCE;
                case REMUNERATION -> key == MandatoryKey.REMUNERATION;
                case TERM -> key == MandatoryKey.TERM;
                case LABOR_PROTECTION -> key == MandatoryKey.LABOR_PROTECTION;
                default -> false;
            };
            if (related) return true;
        }
        return false;
    }

    static boolean supportsMissing(MandatoryKey key, ContractReviewCitation citation) {
        return contractLaw(citation, 17)
                && (citation.paragraphNo() == null || citation.paragraphNo() == 1)
                && citation.quote().contains(mandatorySubject(key));
    }
}
