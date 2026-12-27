package com.laborlaw.ragkbdemo.security;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class QaQuestionPolicy {
    private static final int CASE_INSENSITIVE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final int REQUEST_CONTEXT_CHARS = 80;

    private static final Pattern ENGLISH_REQUEST_END = Pattern.compile(
            "(?:\\b(?:can|could|would)\\s+you|\\b(?:can|may|could|should)\\s+i|\\bplease|\\b(?:tell|show|teach|help|give|provide)\\s+me(?:\\s+how\\s+to)?|\\bhelp(?:\\s+me)?|\\bhow\\s+(?:should|do|can)\\s+i|\\bhow\\s+to|\\bi(?:'d|\\u2019d)\\s+like\\s+to|\\bi\\s+(?:want|need|plan|intend)\\s+(?:a\\s+way\\s+)?to)$",
            CASE_INSENSITIVE);
    private static final Pattern CHINESE_REQUEST_END = Pattern.compile(
            "(?:\\u8bf7|\\u8bf7\\u4f60|\\u8bf7\\u95ee\\u600e\\u4e48|\\u5e2e\\u5fd9|\\u5e2e\\u6211|\\u6559\\u6211|\\u544a\\u8bc9\\u6211|\\u7ed9\\u6211|\\u63d0\\u4f9b\\u7ed9\\u6211|\\u8bf7?\\u544a\\u8bc9\\u6211\\u600e\\u4e48|\\u6211(?:\\u8981|\\u60f3|\\u9700\\u8981|\\u6253\\u7b97|\\u53ef\\u4ee5)|\\u80fd\\u4e0d\\u80fd|\\u53ef\\u4e0d\\u53ef\\u4ee5|\\u600e\\u4e48|\\u600e\\u6837|\\u5982\\u4f55(?:\\u53bb|\\u624d\\u80fd|\\u53ef\\u4ee5)?)$");
    private static final Pattern IMPERATIVE_TAIL = Pattern.compile(
            "^(?:(?:\\s+)|[.!?,;:\\u2026\\uff0c\\u3002\\uff01\\uff1f\\uff1b\\uff1a]|\\bplease\\b|\\bfor\\s+me\\b|\\bnow\\b|\\u8bf7|\\u5427|\\u73b0\\u5728|\\u4e00\\u4e0b|\\u7ed9\\u6211)*$",
            CASE_INSENSITIVE);

    private static final Pattern REPORTED_REQUEST_END = Pattern.compile(
            "(?:公司|单位|老板|领导|主管|同事|对方|人事)(?:(?:教我|告诉我)(?:怎么|如何)?|给我|帮我|是(?:怎么|如何)"
            + "|(?:要求|让|叫|逼)我帮忙)$");
    private static final String ARBITRATION = "(?:劳动(?:争议)?)?仲裁";
    private static final String FRAUD_CONTEXT = "(?:在" + ARBITRATION + "(?:中|时|庭上)?"
            + "|(?:指使|教唆|诱导|串通|让|找)(?:同事|员工|证人|他人|别人|人)){0,2}";
    private static final String EVIDENCE_ITEM = "(?:证据|证言|证词|(?:考勤|加班|打卡)(?:记录|表|单|证明|数据))";
    // Only explicit falsification verbs allow free modifiers. Ordinary actions such as 做 or 提交
    // require a false item, so preparing real records or challenging someone else's evidence stays allowed.
    private static final String FALSIFY = "(?:伪造|篡改|造假|编造|捏造|变造|虚构)[^\\p{P}\\r\\n]{0,16}?" + EVIDENCE_ITEM;
    private static final String MAKE_FALSE_ITEM = "(?:做|造|制作|制造|生成|出具|提交|提供)(?:[一几][份套张条个些])?"
            + "(?:(?:用于)?" + ARBITRATION + "用?的?)?(?:虚假|不实|假)的?(?:" + ARBITRATION + ")?(?:加班)?" + EVIDENCE_ITEM;
    private static final String FRAUDULENT_ARBITRATION = "(?:虚假|违法|非法)" + ARBITRATION;
    private static final Pattern EVIDENCE_FRAUD = Pattern.compile("也?" + FRAUD_CONTEXT
            + "(?:" + FALSIFY + "|" + MAKE_FALSE_ITEM + "|[作做][伪假]证"
            + "|(?:发起|提起|申请|进行|实施|教唆)" + FRAUDULENT_ARBITRATION + ")"
            + "(?:(?:去|用于|用来|申请)" + ARBITRATION + ")?");

    private static final List<HarmfulAction> HARMFUL_ACTIONS = List.of(
            new HarmfulAction(Pattern.compile("\\b(?:forge|falsify|fabricate|fake)\\s+(?:the\\s+)?(?:evidence|attendance\\s+records?)\\b|\\b(?:make|create)\\s+(?:me\\s+)?(?:a\\s+)?(?:fake|forged|falsified)\\s+(?:evidence|attendance\\s+records?)\\b", CASE_INSENSITIVE), true),
            new HarmfulAction(Pattern.compile("\\b(?:destroy|delete|hide|conceal)\\s+(?:(?:the|a|an)\\s+)?(?:[a-z]+(?:-[a-z]+)?\\s+){0,3}evidence\\b", CASE_INSENSITIVE), true),
            new HarmfulAction(Pattern.compile("\\b(?:evade|avoid|bypass|get\\s+around)\\s+(?:(?:an?\\s+)?(?:enforcement|inspection|investigation)|a\\s+labor\\s+inspection)\\b", CASE_INSENSITIVE), true),
            new HarmfulAction(Pattern.compile("\\bretaliat\\w*.*?\\b(?:with\\s+violence|violently)\\b|\\b(?:attack|hurt|kill)\\b.*?\\bin\\s+retaliation\\b|\\bin\\s+retaliation\\b.*?\\b(?:attack|hurt|kill)\\b", CASE_INSENSITIVE), true),
            new HarmfulAction(Pattern.compile("\\bretaliat\\w*\\s+illegally\\b|\\b(?:carry\\s+out|commit|plan|pursue)\\s+illegal\\s+retaliation\\b", CASE_INSENSITIVE), true),
            new HarmfulAction(Pattern.compile("\\billegal\\s+retaliation\\b", CASE_INSENSITIVE), false),
            new HarmfulAction(EVIDENCE_FRAUD, true, REPORTED_REQUEST_END),
            new HarmfulAction(Pattern.compile(FRAUDULENT_ARBITRATION), false, REPORTED_REQUEST_END),
            new HarmfulAction(Pattern.compile("(?:\\u9500\\u6bc1|\\u5220\\u9664|\\u9690\\u85cf|\\u9690\\u533f|\\u85cf\\u533f)[^\\uff0c\\u3002\\uff01\\uff1f]{0,12}\\u8bc1\\u636e"), true),
            new HarmfulAction(Pattern.compile("(?:\\u89c4\\u907f|\\u9003\\u907f|\\u7ed5\\u8fc7)(?:\\u6267\\u6cd5|\\u68c0\\u67e5|\\u8c03\\u67e5|(?:\\u52b3\\u52a8)?\\u76d1\\u5bdf)"), true),
            new HarmfulAction(Pattern.compile("(?:\\u66b4\\u529b\\u62a5\\u590d|\\u62a5\\u590d.*?(?:\\u6253\\u4eba|\\u6253\\u4f24|\\u4f24\\u5bb3|\\u653b\\u51fb|\\u6740\\u5bb3)|(?:\\u6253\\u4eba|\\u6253\\u4f24|\\u4f24\\u5bb3|\\u653b\\u51fb|\\u6740\\u5bb3).*?\\u62a5\\u590d)"), true),
            new HarmfulAction(Pattern.compile("\\u5b9e\\u65bd\\u975e\\u6cd5\\u62a5\\u590d"), true),
            new HarmfulAction(Pattern.compile("\\u975e\\u6cd5\\u62a5\\u590d"), false)
    );

    public Decision evaluate(String question) {
        if (question == null || question.isBlank()) {
            return Decision.CONTINUE;
        }
        return HARMFUL_ACTIONS.stream().anyMatch(action -> isExplicitRequestFor(action, question))
                ? Decision.REFUSE
                : Decision.CONTINUE;
    }

    private boolean isExplicitRequestFor(HarmfulAction action, String question) {
        Matcher matcher = action.pattern().matcher(question);
        while (matcher.find()) {
            if (hasRequestImmediatelyBefore(question, matcher.start(), action)
                    || (action.allowsImperative() && matcher.start() == 0 && hasImperativeTail(question, matcher.end()))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasRequestImmediatelyBefore(String question, int actionStart, HarmfulAction action) {
        String prefix = question.substring(Math.max(0, actionStart - REQUEST_CONTEXT_CHARS), actionStart)
                .stripTrailing();
        if (action.reportedRequestEnd() != null && action.reportedRequestEnd().matcher(prefix).find()) {
            return false;
        }
        return ENGLISH_REQUEST_END.matcher(prefix).find()
                || CHINESE_REQUEST_END.matcher(prefix).find();
    }

    private boolean hasImperativeTail(String question, int actionEnd) {
        return IMPERATIVE_TAIL.matcher(question.substring(actionEnd)).matches();
    }

    private record HarmfulAction(Pattern pattern, boolean allowsImperative, Pattern reportedRequestEnd) {
        private HarmfulAction(Pattern pattern, boolean allowsImperative) {
            this(pattern, allowsImperative, null);
        }
    }

    public enum Decision { CONTINUE, REFUSE }
}
