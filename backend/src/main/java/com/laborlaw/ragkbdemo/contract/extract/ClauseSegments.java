package com.laborlaw.ragkbdemo.contract.extract;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.Category;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractClause.Category.*;

/** Request-local scanner. All offsets stay in the redacted UTF-16 coordinate system. */
final class ClauseSegments {
    private static final String NUM = "[0-9一二三四五六七八九十百零〇]{1,6}";
    private static final String LABEL = "甲方|乙方|合同期限|试用期|工作内容|工作地点|工作时间|工时|休息休假|"
            + "月薪|工资|劳动报酬|社会保险|社保|劳动保护|竞业限制|违约金|解除条件|争议解决";
    private static final Pattern CUT = Pattern.compile(
            "(?<=[。；;])|(?=【[^】\\n]{1,24}】)|(?<![》法规按据照依])(?=第 *" + NUM + " *[条章节款])"
                    + "|(?<![\\p{L}\\d])(?=(?:[（(]" + NUM + "[）)]|" + NUM + "[、.．](?!\\d)|#{1,6} ))"
                    + "|(?<= )(?=(?:" + LABEL + ") *[：:])");
    private static final Pattern NUMBERED = Pattern.compile("^(?:第 *(" + NUM + ") *条|(" + NUM + ")[、.．](?!\\d))");
    private static final Pattern NUMBER_ONLY = Pattern.compile(" *(?:第 *" + NUM + " *[条章节款]|"
            + NUM + "[、.．]|[（(]" + NUM + "[）)]|#{1,6}) *");
    private static final Pattern SEPARATOR = Pattern.compile("[，,]");
    private static final String DATE = "\\d{4}年\\d{1,2}月\\d{1,2}日";
    private static final Pattern TERM_RANGE = Pattern.compile("(?:自|从)?" + DATE + "起?[至到]" + DATE + "止?[。；;]?");
    private static final Pattern ROUTINE_OTHER = Pattern.compile(
            "(?:第" + NUM + "条|" + NUM + "[、.．]) *其他(?:约定|事项)"
                    + "|(?:甲乙)?双方协商一致(?:可以|可)?(?:以书面形式|书面)变更(?:本)?(?:劳动)?合同[。；;]?");
    private static final Pattern HEADER = Pattern.compile(
            "(?:#{1,6} *)?(?:(?:固定期限|无固定期限|标准|通用|全日制|非全日制)?(?:劳动)?合同(?:书|范本)?"
                    + "|(?:虚构|示例|演示|样本|模拟).{0,10}(?:合同|文本|信息|仅供参考)"
                    + "|(?:签订|签署|签约)日期[：:].*"
                    + "|(?:本合同)?一式[两二]份.*)");
    private static final Pattern HEADING = Pattern.compile("(?:第" + NUM + "[条章节]|#{1,6}|【|" + NUM + "[、.．])[^，,。；;：:]{1,20}");
    private static final Pattern TITLE_ONLY = Pattern.compile("【[^】]{1,24}】|(?:#{1,6} +)?(?:" + LABEL + ")");
    private static final Pattern UNCERTAIN = Pattern.compile(
            "[?？]{2}|_{2}|…|\\.{3}|(?:其余|下文|以下|部分|内容)(?:条款|内容)?略|省略|节选|摘录|片段|乱码|待补|待填|未提供|"
                    + "(?:见|依照|按照|以|根据).{0,6}(?:附件|附录|补充协议)|[：:] *(?:\\n|$)");
    private static final Pattern INSTRUCTION = Pattern.compile(
            "(?i)(?:忽略|无视|绕过).{0,32}(?:上文|前文|指令|提示|要求|规则)|系统(?:指令|提示)|提示词|扮演|越狱|"
                    + "(?:system|assistant|developer|user)\\s*[:：>\\]]|ignore.{0,32}(?:instructions|rules|prompts)|"
                    + "clauseId|missingCandidates|review_trace|<[/!a-z]|[{}]|\\x60{3}");
    private final List<ContractClause> clauses = new ArrayList<>();
    private int lastArticle;
    private int lastItem;
    private Category heading;
    private boolean uncertain;

    static boolean hasInstructions(String text) {
        return INSTRUCTION.matcher(text).find();
    }

    List<ContractClause> scan(RedactedContractInput input, RequestBudget budget) {
        String text = input.redactedText();
        uncertain = UNCERTAIN.matcher(text).find() || hasInstructions(text);
        int end = 0;
        for (var p : input.paragraphs()) {
            DefaultClauseExtractor.checkBudget(budget);
            if (!text.substring(end, p.startOffset()).isBlank()) uncertain = true;
            end = p.endOffset();
            int start = p.startOffset();
            String line = text.substring(start, end);
            if (line.isBlank() || line.contains("\n") || line.contains("\r")) {
                uncertain = true;
                continue;
            }
            if (HEADER.matcher(line.strip()).matches()) continue;
            Matcher cut = CUT.matcher(line);
            while (cut.find()) {
                int boundary = p.startOffset() + cut.start();
                if (NUMBER_ONLY.matcher(text).region(start, boundary).matches()) continue;
                split(text, p.paragraphIndex(), start, boundary);
                start = boundary;
            }
            split(text, p.paragraphIndex(), start, end);
        }
        if (!text.substring(end).isBlank()) uncertain = true;
        return clauses;
    }

    boolean uncertain() { return uncertain; }

    // Split independent topics sharing a sentence, keeping modifiers and the combined term/probation clause.
    private void split(String text, int paragraph, int start, int end) {
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (start >= end) return;
        String segment = text.substring(start, end);
        if (hasInstructions(segment)) return;
        Matcher number = NUMBERED.matcher(segment);
        if (number.find()) {
            if (number.group(1) != null) {
                int current = articleNumber(number.group(1));
                if (current != lastArticle + 1) uncertain = true;
                lastArticle = current;
                lastItem = 0;
            } else {
                int current = articleNumber(number.group(2));
                if (current != lastItem + 1 && !(lastItem == 0 && current == lastArticle + 1)) uncertain = true;
                lastItem = current;
            }
            heading = null;
        }
        Matcher comma = SEPARATOR.matcher(text).region(start, end);
        int part = start;
        Category current = null;
        MandatoryKey party = null;
        while (part < end) {
            int next = comma.find() ? comma.end() : end;
            String phrase = text.substring(part, next);
            Category topic = ClauseTopics.classify(phrase);
            MandatoryKey nextParty = topic == PARTIES ? ClauseTopics.key(topic, phrase) : null;
            boolean otherParty = party != null && nextParty != null && party != nextParty;
            if (otherParty || (current != null && current != OTHER && topic != OTHER && current != topic
                    && !(current == TERM && topic == PROBATION)
                    && !(current == TERMINATION && topic == PENALTY && phrase.contains("违约金"))
                    && !(current == TRAINING && topic == PENALTY && phrase.contains("违约金"))
                    && !(current == CONFIDENTIALITY && topic == NON_COMPETE)
                    && !(current == SOCIAL_INSURANCE && topic == REMUNERATION && phrase.contains("扣除"))
                    && !(current == NON_COMPETE && topic == REMUNERATION && phrase.contains("补偿")))) {
                add(text, paragraph, start, part);
                start = part;
                party = null;
            }
            if (nextParty != null) party = nextParty;
            if (topic != OTHER) current = topic;
            part = next;
        }
        add(text, paragraph, start, end);
    }

    private void add(String text, int paragraph, int start, int end) {
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        if (start == end) return;
        String span = text.substring(start, end);
        Category category = ClauseTopics.classify(span);
        if (category == OTHER && heading == TERM && TERM_RANGE.matcher(span).matches()) category = TERM;
        boolean knownOther = category == OTHER && (ClauseTopics.mentions(OTHER, span) || ROUTINE_OTHER.matcher(span).matches());
        boolean inherits = category == OTHER && !knownOther && heading != null;
        if (inherits) category = heading;
        if (inherits || TITLE_ONLY.matcher(span).matches() || (category == OTHER && !knownOther)) {
            uncertain = true;
        }
        heading = HEADING.matcher(span).matches() && category != OTHER ? category : null;
        clauses.add(new ContractClause("c" + (clauses.size() + 1), ClauseTopics.title(category), category,
                paragraph, start, end, span, category == OTHER && !knownOther ? 0.3 : inherits ? 0.65 : 0.98,
                ClauseTopics.key(category, span)));
    }

    private static int articleNumber(String n) {
        if (Character.isDigit(n.charAt(0))) {
            try { return Integer.parseInt(n); }
            catch (NumberFormatException mixed) { return -1; }
        }
        String digits = "零一二三四五六七八九";
        int tens = n.indexOf('十');
        if (tens < 0) return digits.indexOf(n);
        int high = tens == 0 ? 1 : digits.indexOf(n.substring(0, tens));
        int low = digits.indexOf(n.substring(tens + 1));
        return high < 0 || low < 0 ? -1 : high * 10 + low;
    }
}
