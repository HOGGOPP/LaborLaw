package com.laborlaw.ragkbdemo.contract.extract;

import com.laborlaw.ragkbdemo.contract.api.ContractClause.Category;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;

import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractClause.Category.*;

/** Ordered by specificity. Titles and mandatory keys always come from local rules. */
final class ClauseTopics {
    private record Rule(Category category, String title, Pattern pattern) {
        Rule(Category category, String title, String pattern) {
            this(category, title, Pattern.compile(pattern));
        }
    }

    private static final Rule[] RULES = {
            new Rule(DISPUTE_RESOLUTION, "争议解决与管辖", "争议|争端|纠纷|管辖|仲裁|诉讼|人民法院"),
            new Rule(PENALTY, "违约责任", "违约金|违约责任|罚款|赔偿金"),
            new Rule(NON_COMPETE, "竞业限制", "竞业|同业竞争|竞岗限制|(?:不得|禁止).{0,18}(?:经营|从事|生产).{0,12}同类(?:业务|产品)"),
            new Rule(CONFIDENTIALITY, "保密义务", "保密|商业秘密|知识产权"),
            new Rule(LABOR_PROTECTION, "劳动保护与职业危害防护",
                    "劳动保护|劳动条件|职业(?:病|性?危害|健康|安全|卫生)|安全生产|劳动安全|防护用品|劳保|作业条件|工作条件|工作环境|停工留薪"),
            new Rule(TRAINING, "培训与服务期", "培训|服务期"),
            new Rule(TERMINATION, "合同解除与终止", "解除|终止|解聘|辞退|辞职|离职|解雇|裁员|开除"),
            new Rule(PROBATION, "试用期", "试用|试岗"),
            new Rule(SOCIAL_INSURANCE, "社会保险与公积金", "社会保险|社保|参保|[五三]险|公积金|(?:工伤|养老|失业|医疗|生育)保险"),
            new Rule(WORKING_HOURS, "工作时间与加班",
                    "工作时间|工时|上下班|加班|延长工作|每日工作|每天工作|每周工作|工作.{0,5}小时|轮班|排班|倒班"),
            new Rule(LEAVE, "休息休假", "休息|休假|年假|调休|病假|产假|双休|节假日|公休|假期|事假|带薪假|休[一二两12]"),
            new Rule(REMUNERATION, "劳动报酬", "报酬|工资|月薪|年薪|薪资|薪酬|薪金|底薪|发薪|奖金|津贴|补贴|提成|计件"),
            new Rule(TERM, "劳动合同期限",
                    "合同期|合同为期|合同有效期|固定期限|合同自|用工期限|完成一定工作任务|期限为|聘期|自.{0,12}起(?:履行|生效)"),
            new Rule(WORK_LOCATION, "工作地点", "工作地|工作场所|工作区域|办公地|履行地|派驻|驻地"),
            new Rule(WORK_CONTENT, "工作内容", "工作内容|工作任务|岗位|职责|职务|职位|担任|从事|工种|负责.{1,16}工作"),
            new Rule(PARTIES, "合同双方",
                    "甲方|乙方|甲乙双方.{0,24}订立本合同|用人单位|劳动者|雇主|雇员|双方主体|当事人|委托代理人|单位名称|公司名称|代表人|负责人|"
                            + "住所|住址|地址|姓名|身份证|证件|签章|签字|统一社会信用|电话|手机|银行卡|邮箱|联系方|\\[单位]"),
            new Rule(OTHER, "其他约定", "法律.{0,4}法规.{0,24}其他事项")
    };
    private static final Map<Category, Rule> BY_CATEGORY = new EnumMap<>(Category.class);
    private static final Pattern EMPLOYEE = Pattern.compile("乙方|劳动者|雇员|住址|身份证|证件|(?<!\\[)姓名");
    private static final Pattern EMPLOYER = Pattern.compile("甲方|用人单位|雇主|单位名称|公司名称|住所|代表人|负责人|\\[单位]");

    static {
        for (Rule rule : RULES) BY_CATEGORY.put(rule.category(), rule);
    }

    private ClauseTopics() {}

    static Category classify(String text) {
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(text).find()) return rule.category();
        }
        return OTHER;
    }

    static boolean mentions(Category category, String text) {
        return BY_CATEGORY.get(category).pattern().matcher(text).find();
    }

    static String title(Category category) {
        return BY_CATEGORY.get(category).title();
    }

    static MandatoryKey key(Category category, String text) {
        return switch (category) {
            case PARTIES -> EMPLOYER.matcher(text).find() ? MandatoryKey.EMPLOYER
                    : EMPLOYEE.matcher(text).find() ? MandatoryKey.EMPLOYEE : null;
            case TERM -> MandatoryKey.TERM;
            case PROBATION -> text.contains("合同期") || text.contains("固定期限") ? MandatoryKey.TERM : null;
            case WORK_CONTENT, WORK_LOCATION -> MandatoryKey.WORK_CONTENT_AND_LOCATION;
            case WORKING_HOURS, LEAVE -> MandatoryKey.HOURS_AND_LEAVE;
            case REMUNERATION -> MandatoryKey.REMUNERATION;
            case SOCIAL_INSURANCE -> hasInsurance(text) ? MandatoryKey.SOCIAL_INSURANCE : null;
            case LABOR_PROTECTION -> MandatoryKey.LABOR_PROTECTION;
            case OTHER -> mentions(OTHER, text) ? MandatoryKey.OTHER_REQUIRED : null;
            default -> null;
        };
    }

    static boolean hasInsurance(String text) {
        return mentions(SOCIAL_INSURANCE, text.replace("公积金", ""));
    }
}
