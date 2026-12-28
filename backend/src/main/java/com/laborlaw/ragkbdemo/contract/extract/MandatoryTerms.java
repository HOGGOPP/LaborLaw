package com.laborlaw.ragkbdemo.contract.extract;

import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractClause.Category.*;
import static com.laborlaw.ragkbdemo.contract.extract.ClauseTopics.mentions;

/** Article 17 presence checks are independent of a clause's single primary category. */
final class MandatoryTerms {
    private static final Pattern UNIT = Pattern.compile("单位名称|公司名称|企业名称|\\[单位]|(?:甲方|用人单位|雇主)(?:[：:]|为[^，。；\\n]{2,40}[，,]住所)");
    private static final Pattern UNIT_ADDRESS = Pattern.compile("住所|注册地|单位地址|公司地址|办公地址|甲方[^。；\\n]{0,80}地址");
    private static final Pattern REPRESENTATIVE = Pattern.compile("法定代表人|法人代表|主要负责人|负责人");
    private static final Pattern PERSON = Pattern.compile(
            "(?<!\\[)姓名|(?:乙方|劳动者|雇员)(?:[（(][^()（）\\n]{1,16}[)）])?(?:[：:]|\\[姓名])");
    private static final Pattern HOME = Pattern.compile("住址|居住地|户籍地|家庭地址|现住|家住|乙方[^。；\\n]{0,80}(?:地址|[，,]住[^，。；\\n]{2,40}[，,])");
    private static final Pattern DOCUMENT = Pattern.compile("身份证|证件|护照|\\[REDACTED_IDENTITY]");
    private static final Pattern CONTRACT_TERM = Pattern.compile(
            "合同期|合同有效期|固定期限|合同自|用工期限|完成一定工作任务|(?:^|[。；\\n])期限为");
    private static final Pattern PROTECTION = Pattern.compile("劳动保护|劳动安全|安全生产|劳保|防护用品");
    private static final Pattern CONDITIONS = Pattern.compile("劳动条件|作业条件|工作条件|工作环境");
    private static final Pattern HAZARDS = Pattern.compile("职业(?:病|危害|健康|卫生|安全)|职业性危害");

    private MandatoryTerms() {}

    static List<MandatoryKey> missing(RedactedContractInput input) {
        String text = input.redactedText().replace(" ", "");
        List<MandatoryKey> missing = new ArrayList<>();
        if (!all(text, UNIT, UNIT_ADDRESS, REPRESENTATIVE)) missing.add(MandatoryKey.EMPLOYER);
        if (!all(text, PERSON, HOME, DOCUMENT)) missing.add(MandatoryKey.EMPLOYEE);
        if (!CONTRACT_TERM.matcher(text).find() && input.localFacts().termMonths() == null
                && !Boolean.TRUE.equals(input.localFacts().openEnded())) missing.add(MandatoryKey.TERM);
        if (!mentions(WORK_CONTENT, text) || !mentions(WORK_LOCATION, text)) {
            missing.add(MandatoryKey.WORK_CONTENT_AND_LOCATION);
        }
        if (!mentions(WORKING_HOURS, text) || !mentions(LEAVE, text)) missing.add(MandatoryKey.HOURS_AND_LEAVE);
        if (!mentions(REMUNERATION, text)) missing.add(MandatoryKey.REMUNERATION);
        if (!ClauseTopics.hasInsurance(text)) missing.add(MandatoryKey.SOCIAL_INSURANCE);
        if (!all(text, PROTECTION, CONDITIONS, HAZARDS)) missing.add(MandatoryKey.LABOR_PROTECTION);
        // Item 9 depends on additional applicable law. Its absence cannot be established from text alone.
        return missing;
    }

    private static boolean all(String text, Pattern... required) {
        for (Pattern field : required) {
            if (!field.matcher(text).find()) return false;
        }
        return true;
    }
}
