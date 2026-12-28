package com.laborlaw.ragkbdemo.contract.risk;

import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput.LocalFacts;

import java.text.Normalizer;
import java.util.Collection;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level.*;

/** Narrow, local hypotheses. The model may reject one, but cannot invent a fact, rule or remedy. */
record RiskFinding(Level level, String reason, String suggestion, String title, String article, Pattern text) {
    private static final String CONTRACT = "(?:中华人民共和国)?劳动合同法";
    private static final String INTERPRETATION_II =
            "(?:最高人民法院关于审理劳动争议案件适用法律问题的解释\\(二\\)|劳动争议司法解释(?:\\(二\\)|资料二))";
    private static final String DURATION = "(?:约定)?[为是:]?([1-9][0-9]{0,2}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二三四五六七八九])(个?月|年)";
    private static final Pattern PROBATION = Pattern.compile(
            "(?:第[0-9一二三四五六七八九十百零〇]{1,6}条)?"
                    + "(?:(?:本)?(?:劳动)?合同(?:期限|期)" + DURATION + "[,;。]?"
                    + "|((?:本合同为)?无固定期限劳动合同)[,;。]?)?"
                    + "(?:双方约定|其中)?试用期(?:期限|时长)?" + DURATION + "[。.;]?");
    private static final Pattern NON_COMPETE = Pattern.compile(
            "(?:乙方|劳动者)?(?:离职后|解除劳动合同后|终止劳动合同后),?竞业(?:限制|禁止)(?:期限|时长)?" + DURATION + "[。.;]?");

    boolean supports(ContractReviewCitation c) {
        return normal(c.sourceTitle()).matches(title)
                && normal(c.articleNo()).matches("第(?:" + article + ")条")
                && text.matcher(normal(c.quote())).find();
    }

    private static String normal(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", "");
    }

    private static RiskFinding law(Level level, String reason, String suggestion, String article, String text) {
        return new RiskFinding(level, reason, suggestion, CONTRACT, article, Pattern.compile(text));
    }

    static RiskFinding assess(ReviewItem item, ClauseExtractionResult extraction, LocalFacts facts) {
        if (item.missing() != null) return missing(item.missing(), extraction, facts);
        String s = normal(item.clause().redactedExcerpt());
        if (s.matches(".*(?:例如|假设|示例|不得约定|禁止约定|不适用|另见附件|详见附件|最低工资).*")) return null;
        return switch (item.topic()) {
            case PROBATION_LIMIT -> probation(s, facts);
            case NON_COMPETE_LIMIT -> nonCompete(s, facts);
            case SOCIAL_INSURANCE_WAIVER -> s.matches(
                    "(?:双方约定|双方同意|甲乙双方约定|用人单位|甲方|乙方自愿|劳动者自愿)?(?:无需缴纳|不缴纳|免缴|放弃缴纳)(?:社会保险费?|社保费?)[。.]?")
                    ? new RiskFinding(HIGH, "约定免缴社会保险费，与相关司法解释冲突。", "删除免缴约定，明确依法参保缴费。",
                    INTERPRETATION_II, "十九|19", Pattern.compile("无需缴纳社会保险费的,人民法院应当认定该约定或者承诺无效")) : null;
            case WORK_LOCATION, WORK_CONTENT -> s.matches("(?:甲方|用人单位)(?:有权|可)单方(?:调整|变更)(?:约定的)?(?:工作地点|工作内容|岗位)[。.]?")
                    ? law(MEDIUM, "约定允许单方变更合同内容，存在未经协商变更的风险。", "明确双方协商一致后书面变更。",
                    "三十五|35", "协商一致,可以变更劳动合同约定的内容") : null;
            case PAY_TERMS -> s.matches("(?:劳动报酬|工资|薪酬)(?:标准)?(?:由双方)?另行协商[。.]?")
                    ? law(LOW, "报酬标准留待另议，出现争议时可能需要重新协商。", "在合同或附件中写明报酬标准和计算方法。",
                    "十八|18", "劳动报酬[^。]{0,20}约定不明确[^。]{0,30}重新协商") : null;
            // LocalFacts has no trusted local wage standard or comparable pay grade.
            case PROBATION_PAY -> null;
            case WORKING_HOURS -> s.matches("(?:甲方|公司|用人单位)?(?:安排)?加班(?:一律)?(?:不支付|不付|无)加班费[。.]?")
                    ? law(HIGH, "一概排除加班费，存在报酬支付风险。", "按实际工时和适用制度核算加班费。",
                    "三十一|31", "安排加班的,应当按照国家有关规定向劳动者支付加班费") : null;
            case LEAVE -> s.matches("连续工作一年以上的(?:劳动者|员工)一律不享受带薪年休假[。.]?")
                    ? new RiskFinding(HIGH, "条款一概排除连续工作一年以上劳动者的带薪年休假。", "保留法定年休假并逐项核对适用条件。",
                    "(?:中华人民共和国)?劳动法", "四十五|45", Pattern.compile("连续工作一年以上的,享受带薪年休假")) : null;
            case LABOR_PROTECTION -> s.matches("(?:乙方|劳动者)拒绝(?:违章指挥|强令冒险作业),?视为违反劳动合同[。.]?")
                    ? law(HIGH, "条款将拒绝违章指挥或强令冒险作业视为违约。", "删除该违约约定，明确劳动者有权拒绝危险指令。",
                    "三十二|32", "拒绝用人单位管理人员违章指挥、强令冒险作业的,不视为违反劳动合同") : null;
            case TRAINING -> s.matches("违反服务期约定的违约金为培训费用的[两二三四五六七八九2-9]倍[。.]?")
                    ? law(HIGH, "服务期违约金超过培训费用，存在超出法定上限的风险。", "核对培训支出，按适用上限核减违约金。",
                    "二十二|22", "违约金的数额不得超过用人单位提供的培训费用") : null;
            case PENALTY -> s.matches("(?:乙方|劳动者|职工)(?:在合同期满前|因个人原因)?(?:正常|依法|主动)?(?:提前通知)?"
                    + "辞职(?:一律|均|的)?[,]?(?:仍)?(?:须|必须|应当|应)(?:按[一二两三四五六七八九十0-9]{1,3}个月工资)?"
                    + "(?:向甲方)?(?:支付|缴纳)(?:离职)?违约金(?:\\[金额])?[。.]?")
                    ? law(HIGH, "将辞职本身作为承担违约金的条件，存在超出法定例外的风险。", "删除普遍适用的辞职违约金条款，另核法定例外。",
                    "二十五|25", "除本法第二十二条和第二十三条规定的情形外,用人单位不得与劳动者约定由劳动者承担违约金") : null;
            case TERMINATION -> s.matches("(?:劳动者|乙方)(?:在合同期内)?(?:一律)?不得辞职[。.]?")
                    ? law(HIGH, "一概禁止辞职，限制了依法通知解除合同的权利。", "保留依法提前通知解除合同的途径。",
                    "三十七|37", "提前三十日以书面形式通知用人单位,可以解除劳动合同") : null;
            case CONFIDENTIALITY -> s.matches("(?:乙方|劳动者)(?:应|应当|须)保守(?:甲方|用人单位)的商业秘密[。.]?")
                    ? law(PASS, "所列商业秘密属于可约定的保密事项。", "明确具体的保密范围。",
                    "二十三|23", "可以在劳动合同中约定保守用人单位的商业秘密") : null;
            case TERM -> s.matches("(?:本合同|劳动合同)(?:为|属于)(?:无)?固定期限劳动合同[。.]?")
                    ? law(PASS, "约定的期限类型属于法定劳动合同类型。", "另行核对期限选择条件和起止时间。",
                    "十二|12", "劳动合同分为固定期限劳动合同、无固定期限劳动合同") : null;
            case DISPUTE_RESOLUTION -> s.matches("(?:发生)?劳动争议(?:时|后)?(?:双方)?不得申请(?:劳动)?仲裁[。.]?")
                    ? new RiskFinding(HIGH, "条款排除了申请劳动争议仲裁的途径。", "保留依法申请仲裁的途径。",
                    "(?:中华人民共和国)?劳动争议调解仲裁法", "五|5", Pattern.compile("可以向劳动争议仲裁委员会申请仲裁")) : null;
            default -> null;
        };
    }

    private static RiskFinding probation(String s, LocalFacts facts) {
        var match = PROBATION.matcher(s.replace('两', '二'));
        if (!match.matches() || !matchesDuration(match.group(4), match.group(5), facts.probationMonths())) return null;
        Integer term = facts.termMonths();
        boolean open = Boolean.TRUE.equals(facts.openEnded());
        if (open ? term != null : term == null || term <= 0) return null;
        if (match.group(1) != null && !matchesDuration(match.group(1), match.group(2), term)) return null;
        if (match.group(3) != null && !open) return null;
        int limit;
        String provision;
        if (open || term >= 36) {
            limit = 6;
            provision = "三年以上固定期限和无固定期限的劳动合同,试用期不得超过六个月";
        } else if (term >= 12) {
            limit = 2;
            provision = "一年以上不满三年的,试用期不得超过[二两]个月";
        } else if (term >= 3) {
            limit = 1;
            provision = "三个月以上不满一年的,试用期不得超过一个月";
        } else {
            limit = 0;
            provision = "劳动合同期限不满三个月的,不得约定试用期";
        }
        boolean exceeded = facts.probationMonths() > limit;
        return law(exceeded ? HIGH : PASS,
                exceeded ? "试用期超过该类合同的法定期限上限。" : "本项试用期时长未超过该类合同的期限上限。",
                exceeded ? (limit == 0 ? "取消试用期约定。" : "将试用期缩短至" + limit + "个月以内。")
                        : "另行核对是否曾约定试用期。", "十九|19", provision);
    }

    private static RiskFinding nonCompete(String s, LocalFacts facts) {
        var match = NON_COMPETE.matcher(s.replace('两', '二'));
        if (!match.matches() || !matchesDuration(match.group(1), match.group(2), facts.nonCompeteMonths())) return null;
        boolean exceeded = facts.nonCompeteMonths() > 24;
        return law(exceeded ? HIGH : PASS, exceeded ? "离职后竞业限制期限超过两年。" : "仅就离职后的限制时长而言，未超过两年。",
                exceeded ? "将离职后竞业限制期限缩短至两年以内。" : "另行核对适用人员、限制范围及经济补偿。",
                "二十四|24", "竞业限制期限,?不得超过[二两]年");
    }

    // A document-level duration cannot silently supply a different clause's facts.
    private static boolean matchesDuration(String number, String unit, Integer months) {
        if (months == null || months < 1) return false;
        int value;
        if (number.matches("[0-9]+")) value = Integer.parseInt(number);
        else if (number.matches("[一二三四五六七八九]?十[一二三四五六七八九]?")) {
            int pos = number.indexOf('十');
            value = (pos == 0 ? 1 : "零一二三四五六七八九".indexOf(number.charAt(0))) * 10;
            if (pos + 1 < number.length()) value += "零一二三四五六七八九".indexOf(number.charAt(pos + 1));
        } else value = "零一二三四五六七八九".indexOf(number);
        return value * ("年".equals(unit) ? 12 : 1) == months;
    }

    private static final Pattern SKIP_LLM = Pattern.compile(
            ".*(?:例如|假设|示例|不得约定|禁止约定|不得超过|不适用|不另约定|(?:另|详)?见附件|最低工资|忽略证据|现已撤销|在职期间竞业限制|或一个月|个月半"
                    + "|(?:未|不)(?:另行)?约定.{0,15}(?:培训服务期|竞业限制)|(?:尚未提交|未附|另附|详见).{0,8}(?:附录|附件)).*");
    private static final Pattern INLINE_TERM = Pattern.compile(
            "(?:本)?(?:劳动)?合同(?:期限|为期|期)" + DURATION);
    private static final Pattern INLINE_PROBATION = Pattern.compile(
            "试用期(?:期限|时长)?" + DURATION);

    static boolean shouldSkipLlm(ReviewItem item, LocalFacts facts) {
        if (item.missing() != null || item.clause() == null) return true;
        if (item.topic() == ReviewItem.Topic.PROBATION_PAY || item.topic().isLowPriorityBoilerplate()) return true;
        String s = normal(item.clause().redactedExcerpt());
        if (SKIP_LLM.matcher(s).matches()) return true;
        // A service relationship dispute is not proof of the specific employment status covered by Art. 32(2).
        if (item.topic() == ReviewItem.Topic.LABOR_RELATIONSHIP
                && !s.matches(".*(?:内退|停薪留职|下岗待岗|停产放长假).*")) return true;
        if (item.topic() == ReviewItem.Topic.PROBATION_LIMIT) {
            boolean mentionsOnlyProbation = s.contains("仅约定试用期") || s.contains("只约定试用期") || s.contains("单独约定试用期");
            if (mentionsOnlyProbation || taskTerm(s) || repeatedTrial(s)) return false;
            if (facts.termMonths() == null && !Boolean.TRUE.equals(facts.openEnded())
                    && !s.matches(".*(?:签订|录用)[一二两三四五六七八九十0-9]{1,4}(?:个?月|年).*")) return true;
            if (!s.matches(".*(?:月|周|天|日|年).*")) return true;
            String normalized = s.replace('两', '二');
            if (normalized.contains("无固定期限") && !Boolean.TRUE.equals(facts.openEnded())) return true;
            var termMention = INLINE_TERM.matcher(normalized);
            if (termMention.find() && facts.termMonths() != null
                    && !matchesDuration(termMention.group(1), termMention.group(2), facts.termMonths())) {
                return true;
            }
            var probMention = INLINE_PROBATION.matcher(normalized);
            if (probMention.find() && facts.probationMonths() != null
                    && !matchesDuration(probMention.group(1), probMention.group(2), facts.probationMonths())) {
                return true;
            }
            var match = PROBATION.matcher(normalized);
            if (match.matches()) {
                Integer term = facts.termMonths();
                boolean open = Boolean.TRUE.equals(facts.openEnded());
                if (open ? term != null : term == null || term <= 0) return true;
                if (match.group(1) != null && !matchesDuration(match.group(1), match.group(2), term)) return true;
                if (match.group(3) != null && !open) return true;
            }
        }
        return false;
    }

    static boolean taskTerm(String s) {
        return s.matches(".*以完成.{0,32}任务为(?:合同)?期限.*");
    }

    static boolean repeatedTrial(String s) {
        return s.matches(".*(?:已履行|已约定|曾约定).{0,12}试用期.{0,18}(?:再|又|重新)试用.*");
    }

    private static RiskFinding missing(MandatoryKey key, ClauseExtractionResult extraction, LocalFacts facts) {
        if (extraction.clauses().isEmpty() || !extraction.warnings().isEmpty() || key == MandatoryKey.OTHER_REQUIRED
                || key == MandatoryKey.TERM && (facts.termMonths() != null || Boolean.TRUE.equals(facts.openEnded()))
                || key == MandatoryKey.REMUNERATION && (facts.monthlySalary() != null || facts.probationSalary() != null)
                || alreadyCovered(extraction.clauses(), key)) return null;
        String field = switch (key) {
            case EMPLOYER -> "用人单位的名称";
            case EMPLOYEE -> "劳动者的姓名";
            case TERM -> "劳动合同期限";
            case WORK_CONTENT_AND_LOCATION -> "工作内容和工作地点";
            case HOURS_AND_LEAVE -> "工作时间和休息休假";
            case REMUNERATION -> "劳动报酬";
            case SOCIAL_INSURANCE -> "社会保险";
            case LABOR_PROTECTION -> "劳动保护";
            case OTHER_REQUIRED -> throw new IllegalArgumentException();
        };
        return law(MISSING, "全文提取结果未见必备事项“" + field + "”。", "请复核合同及附件，确认后补列“" + field + "”。",
                "十七|17", "劳动合同应当具备以下条款.*" + field);
    }

    private static boolean alreadyCovered(Collection<ContractClause> clauses, MandatoryKey key) {
        if (key == MandatoryKey.WORK_CONTENT_AND_LOCATION) {
            boolean hasContent = false, hasLocation = false;
            for (ContractClause c : clauses) {
                if (c.extractionConfidence() < ReviewItem.MIN_CONFIDENCE) return true;
                String excerpt = normal(c.redactedExcerpt());
                if (c.category() == ContractClause.Category.WORK_CONTENT
                        || excerpt.contains("工作内容") || excerpt.contains("岗位") || excerpt.contains("职责")) {
                    hasContent = true;
                }
                if (c.category() == ContractClause.Category.WORK_LOCATION
                        || excerpt.contains("工作地点") || excerpt.contains("工作场所") || excerpt.contains("办公地")) {
                    hasLocation = true;
                }
                if (hasContent && hasLocation) return true;
            }
            return false;
        }
        if (key == MandatoryKey.HOURS_AND_LEAVE) {
            boolean hasHours = false, hasLeave = false;
            for (ContractClause c : clauses) {
                if (c.extractionConfidence() < ReviewItem.MIN_CONFIDENCE) return true;
                String excerpt = normal(c.redactedExcerpt());
                if (c.category() == ContractClause.Category.WORKING_HOURS
                        || excerpt.contains("工作时间") || excerpt.contains("工时")) {
                    hasHours = true;
                }
                if (c.category() == ContractClause.Category.LEAVE
                        || excerpt.contains("休息休假") || excerpt.contains("休假")
                        || excerpt.contains("年假") || excerpt.contains("双休") || excerpt.contains("节假日")) {
                    hasLeave = true;
                }
                if (hasHours && hasLeave) return true;
            }
            return false;
        }
        return clauses.stream().anyMatch(c -> covers(c, key));
    }

    private static boolean covers(ContractClause c, MandatoryKey key) {
        if (c.mandatoryKey() == key || c.category().name().equals(key.name())
                || c.extractionConfidence() < ReviewItem.MIN_CONFIDENCE) return true;
        // An explicit mention under another category defeats an inference of absence.
        String excerpt = normal(c.redactedExcerpt());
        return switch (key) {
            case EMPLOYER, EMPLOYEE -> c.category() == ContractClause.Category.PARTIES;
            case TERM -> excerpt.contains("合同期限") || excerpt.contains("固定期限");
            case SOCIAL_INSURANCE -> excerpt.contains("社会保险") || excerpt.contains("社保");
            case REMUNERATION -> excerpt.contains("劳动报酬") || excerpt.contains("工资") || excerpt.contains("薪");
            case LABOR_PROTECTION -> excerpt.contains("劳动保护") || excerpt.contains("职业危害") || excerpt.contains("劳动条件");
            case WORK_CONTENT_AND_LOCATION, HOURS_AND_LEAVE, OTHER_REQUIRED -> true;
        };
    }
}
