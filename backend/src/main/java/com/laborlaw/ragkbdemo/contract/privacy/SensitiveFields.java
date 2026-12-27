package com.laborlaw.ragkbdemo.contract.privacy;

import com.laborlaw.ragkbdemo.security.QuestionRedactor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.PRIVACY_BLOCKED;
import static com.laborlaw.ragkbdemo.contract.privacy.LocalFactParser.NUMBER;
import static com.laborlaw.ragkbdemo.contract.privacy.LocalFactParser.PAY;

/** Per-call state, never retained by the guard. Keep the field labels needed for the Article 17 check. */
final class SensitiveFields {
    private static final String EMPLOYER = "甲方|用人单位|单位名称|企业名称|公司名称|雇主";
    private static final String PERSON = "乙方|劳动者|员工|雇员|姓名|法定代表人|主要负责人|负责人|法人代表|"
            + "委托代理人|授权代表|联系人|签署人|签名|签字|签章";
    private static final String ADDRESS = "住所地?|住址|地址|居住地|户籍地|家住|现住(?:在)?|工作地点|工作地|办公地点|所在地|注册地";
    private static final String CONTACT = "开户行|开户银行|银行账号|帐号|账号|卡号|银行卡号?|身份证(?:件)?(?:号码?)?|"
            + "证件号码?|护照号码?|统一社会信用代码|组织机构代码|联系电话|联系方式|电话|手机(?:号码?)?|微信号?|邮箱|电子邮件";
    private static final String LABEL = EMPLOYER + "|" + PERSON + "|" + ADDRESS + "|" + CONTACT;
    private static final String ROLE_LABEL = "(?:" + LABEL + "|签字盖章|盖章|签字或盖章)";
    private static final String ROLE = "(?:[（(] *" + ROLE_LABEL + " *[)）] *)?";
    private static final String NEXT = LABEL + "|合同期限|试用期|工作内容|岗位|工作时间|社保|" + PAY;
    private static final String BOUNDARY = "(?=[,，;；。|\\n]|$|(?:" + NEXT + ") *" + ROLE + "[：:=]"
            + "| (?=第[一二三四五六七八九十\\d]{1,4}条|【|(?:" + NEXT + ")[ 为]))";
    private static final String ACTION = "应|须|需|可|不|在|每|自|按|享|遵|同意|承|缴|提供|工作|支付|参加|负责|担任|"
            + "有权|放弃|工资|试用|依法|履行|解除|不得|向|将|与|为乙方|为甲方";
    private static final Pattern BRACKET_LABEL = Pattern.compile(
            "[【\\[](" + LABEL + ")[】\\]] *[:：=]?|((?:" + LABEL + ") *[（(] *"
                    + ROLE_LABEL + " *[)）])(?=[\\p{L}])");
    private static final Pattern MALFORMED_ROLE = Pattern.compile(
            "(?:" + EMPLOYER + "|" + PERSON + ") *[（(](?![^()（）\\n]{1,90}[)）])");
    private static final Pattern ROLE_VALUE = Pattern.compile(
            "(甲方|乙方|劳动者|用人单位) *[（(](?! *" + ROLE_LABEL + " *[)）])"
                    + "([^()（）\\n]{1,90})[)）]( *[:：=])?");
    private static final Pattern BEFORE_ROLE = Pattern.compile(
            "(?<![\\p{IsHan}a-zA-Z])(?!(?:" + LABEL + ") *[（(])([\\p{IsHan}a-zA-Z·]{2,90}?)"
                    + "[（(](?:以下简称|简称|下称)?(乙方|劳动者|雇员|甲方|用人单位)[）)]");
    private static final Pattern FIELD = Pattern.compile(
            "((?:" + LABEL + ") *+" + ROLE + "(?:[:：=] *+|(?<= )(?!" + ACTION + ")))"
                    + "([^,，;；。|\\n]{1,160}?)" + BOUNDARY);
    private static final Pattern MISSING_VALUE = Pattern.compile("(?:" + LABEL + ") *" + ROLE + "[：:=] *(?:\\n|$)");
    private static final Pattern UNMASKED_FIELD = Pattern.compile("(?:" + LABEL + ") *" + ROLE + "[：:=] *+"
            + "(?!\\[(?:单位|姓名|地址|邮箱|隐私|待填|REDACTED_(?:IDENTITY|MOBILE|BANK_CARD))])");
    private static final Pattern PLACEHOLDER = Pattern.compile("_{2,}|-{2,}|[?？]+|待填.*|待补.*|未提供|略");
    private static final Pattern DIRECT_FIELD = Pattern.compile(
            "(?<![\\[（(])(姓名|法定代表人|主要负责人|联系人|户籍地|住址|住所地?|地址|家住|现住(?:在)?|工作地点|"
                    + "居住地|注册地|开户行|统一社会信用代码)(?![：:= \\[（(与和、])(?:为|是|在)?([^,，;；。|\\n]{1,160}?)" + BOUNDARY);
    private static final Pattern NAME = Pattern.compile(
            "(乙方|劳动者|员工|雇员|本人|代表人|签字人)(?:为|是)?"
                    + "(?!" + ACTION + ")"
                    + "([\\p{IsHan}·]{2,5}?)"
                    + "(?=与|向|在|于|和|应当|签订|签署|入职|担任|同意|承诺|[ （(，,。;；：:\\n]|$)");
    private static final Pattern SIGNATORY = Pattern.compile(
            "(与|由|聘用|(?:^|(?<=[。；，,\\n])))(?!甲方|乙方|双方|劳动者|用人单位)([\\p{IsHan}·]{2,5}?)"
                    + "(?=签订|签署|[，, ] *(?:居民)?(?:身份证|护照|住址|手机|电话))");
    private static final Pattern COMPANY = Pattern.compile(
            "[\\p{IsHan}a-zA-Z0-9()（）· -]{2,90}?(?:公司(?!名称|地址|规定|制度)|合伙企业|事务所)");
    private static final Pattern STREET = Pattern.compile(
            "[\\p{IsHan}a-zA-Z0-9 -]{2,60}?(?:街道|大街|街|路|巷|小区|胡同|村|弄)"
                    + "[\\p{IsHan}\\dA-Za-z -]{1,40}?(?:号|栋|幢|单元|室)[\\dA-Za-z号楼栋幢层单元室 -]*+");
    private static final Pattern EMAIL = Pattern.compile(
            "(?i)(?<![a-z0-9_%+.-])[a-z0-9_%+.-]{1,64} *@ *[a-z0-9.-]{1,190}\\.[a-z]{2,24}(?![a-z0-9.-])");
    private static final Pattern BASE_TAG = Pattern.compile("\\[REDACTED_(?:IDENTITY|MOBILE|BANK_CARD)]");
    private static final Pattern MONEY = Pattern.compile(
            "(?:(?:人民币|[￥¥$]|(?i:RMB|CNY)) *" + NUMBER + "|"
                    + NUMBER + " *(?:元|圆|圓|块钱?)|\\d{1,12}(?:\\.\\d+)?[kKwW万萬千仟]|[壹贰叁肆伍陆柒捌玖拾佰仟萬]{2,16})"
                    + "(?:[元圆圓])?(?:[零壹贰叁肆伍陆柒捌玖\\d]+[角分]){0,2}[整正]?");
    private static final Pattern PAY_AMOUNT = Pattern.compile(
            "((?:" + PAY + "|奖金|补贴|津贴|补偿金?|违约金|年薪|时薪|提成|绩效|加班费|大写)"
                    + "[^\\n，,；;。\\[\\d]{0,12}?)(" + NUMBER + ")(?! *[日号倍%％年月天])");
    private static final Pattern PLAIN_AMOUNT = Pattern.compile(
            "(?<!\\d)(?:\\d{1,3}(?:[,，]\\d{3}){1,3}|\\d{4,6}+)(?:\\.\\d+)?(?![\\d年月日])");
    private static final Pattern UNRESOLVED_ID = Pattern.compile(
            "\\d{7}|(?:[\\d〇零一二三四五六七八九][ .*/_·xX-]{0,4}){9}");
    private static final Pattern RESIDUAL = Pattern.compile(
            "@|[壹贰叁肆伍陆柒捌玖拾佰仟萬]"
                    + "|[a-zA-Z0-9]{14,}|(?:身份证号|手机号|银行卡号|账号|护照号|统一社会信用代码)码?+ *+[：:为是]?+ *+[\\p{L}\\d]"
                    + "|(?:有限公司|有限责任公司|股份公司|合伙企业)|(?:人民币|[￥¥]) *[\\d一二三四五六七八九]");
    private final Map<String, String> aliases = new LinkedHashMap<>();
    private int count;

    String mask(String text, QuestionRedactor redactor) {
        text = BRACKET_LABEL.matcher(text).replaceAll("$1$2：");
        if (MISSING_VALUE.matcher(text).find() || MALFORMED_ROLE.matcher(text).find()) throw PRIVACY_BLOCKED.failure();
        String masked = redactor.redact(text);
        count = (int) (BASE_TAG.matcher(masked).results().count() - BASE_TAG.matcher(text).results().count());
        masked = replace(masked, EMAIL, m -> "[邮箱]");
        masked = replace(masked, BEFORE_ROLE, m -> m.group(2) + tag(m.group(2), m.group(1)));
        masked = replace(masked, ROLE_VALUE, m -> {
            String value = tag(m.group(1), m.group(2));
            return m.group(1) + (m.group(3) == null ? value : m.group(3));
        });
        masked = replace(masked, FIELD, this::field);
        if (UNMASKED_FIELD.matcher(masked).find()) throw PRIVACY_BLOCKED.failure();
        masked = replace(masked, DIRECT_FIELD, this::field);
        masked = replace(masked, NAME, this::field);
        masked = replace(masked, SIGNATORY, m -> m.group(1) + tag("姓名", m.group(2)));
        masked = replace(masked, COMPANY, m -> "[单位]");
        masked = replace(masked, STREET, m -> "[地址]");
        for (var alias : aliases.entrySet()) {
            masked = replace(masked, Pattern.compile(alias.getKey(), Pattern.LITERAL), m -> alias.getValue());
        }
        masked = replace(masked, MONEY, m -> "[金额]");
        masked = replace(masked, PAY_AMOUNT, m -> m.group(1) + "[金额]");
        if (UNRESOLVED_ID.matcher(masked).find()) throw PRIVACY_BLOCKED.failure();
        masked = replace(masked, PLAIN_AMOUNT, m -> "[金额]");
        if (RESIDUAL.matcher(masked).find()) throw PRIVACY_BLOCKED.failure();
        return masked;
    }

    int count() { return count; }

    private String field(Matcher m) {
        String label = m.group(1);
        String value = m.group(2).strip();
        if (BASE_TAG.matcher(value).matches() || value.equals("[邮箱]")) return m.group();
        String raw = m.group(2);
        return label + tag(label, value) + raw.substring(raw.stripTrailing().length());
    }

    private String tag(String label, String value) {
        if (PLACEHOLDER.matcher(value).matches()) return "[待填]";
        String tag;
        if (label.matches("(?:" + ADDRESS + ").*")) tag = "[地址]";
        else if (label.matches("(?:" + EMPLOYER + ").*")) tag = "[单位]";
        else if (label.matches("(?:" + PERSON + ").*")) tag = "[姓名]";
        else tag = "[隐私]";
        if ((tag.equals("[姓名]") || tag.equals("[单位]")) && value.length() >= 2 && !value.contains("[")) {
            if (aliases.size() >= 128) throw PRIVACY_BLOCKED.failure();
            aliases.put(value, tag);
        }
        return tag;
    }

    private String replace(String text, Pattern pattern, Function<Matcher, String> mask) {
        Matcher matcher = pattern.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement = mask.apply(matcher);
            if (!replacement.equals(matcher.group())) count++;
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(out).toString();
    }

    @Override
    public String toString() { return "SensitiveFields[private]"; }
}
