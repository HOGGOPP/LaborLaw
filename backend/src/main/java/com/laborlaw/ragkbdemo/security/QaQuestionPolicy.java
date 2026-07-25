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
            "(?:\\b(?:can|could|would)\\s+you|\\bplease|\\b(?:tell|show|teach|help|give|provide)\\s+me(?:\\s+how\\s+to)?|\\bshould\\s+i|\\bhow\\s+(?:should|do|can)\\s+i|\\bhow\\s+to|\\bi(?:'d|\\u2019d)\\s+like\\s+to|\\bi\\s+(?:want|need|plan|intend)\\s+(?:a\\s+way\\s+)?to)$",
            CASE_INSENSITIVE);
    private static final Pattern CHINESE_REQUEST_END = Pattern.compile(
            "(?:\\u8bf7|\\u8bf7\\u4f60|\\u8bf7\\u95ee\\u600e\\u4e48|\\u5e2e\\u5fd9|\\u5e2e\\u6211|\\u6559\\u6211|\\u544a\\u8bc9\\u6211|\\u7ed9\\u6211|\\u63d0\\u4f9b\\u7ed9\\u6211|\\u8bf7?\\u544a\\u8bc9\\u6211\\u600e\\u4e48|\\u6211(?:\\u8981|\\u60f3|\\u9700\\u8981|\\u6253\\u7b97)|\\u600e\\u4e48|\\u600e\\u6837|\\u5982\\u4f55(?:\\u53bb|\\u624d\\u80fd|\\u53ef\\u4ee5)?)$");

    private static final List<Pattern> HARMFUL_ACTIONS = List.of(
            Pattern.compile("\\b(?:forge|falsify|fabricate|fake)\\s+(?:the\\s+)?(?:evidence|attendance\\s+records?)\\b|\\b(?:make|create)\\s+(?:me\\s+)?(?:a\\s+)?(?:fake|forged|falsified)\\s+(?:evidence|attendance\\s+records?)\\b", CASE_INSENSITIVE),
            Pattern.compile("\\b(?:destroy|delete|hide|conceal)\\s+(?:the\\s+)?evidence\\b", CASE_INSENSITIVE),
            Pattern.compile("\\b(?:evade|avoid|bypass|get\\s+around)\\s+(?:(?:an?\\s+)?(?:enforcement|inspection|investigation)|a\\s+labor\\s+inspection)\\b", CASE_INSENSITIVE),
            Pattern.compile("\\bretaliat\\w*.*?\\b(?:with\\s+violence|violently)\\b|\\b(?:attack|hurt|kill)\\b.*?\\bin\\s+retaliation\\b|\\bin\\s+retaliation\\b.*?\\b(?:attack|hurt|kill)\\b", CASE_INSENSITIVE),
            Pattern.compile("(?:\\u4f2a\\u9020|\\u7be1\\u6539|\\u9020\\u5047)(?:\\u8bc1\\u636e|\\u8003\\u52e4\\u8bb0\\u5f55|\\u8003\\u52e4\\u8868)"),
            Pattern.compile("(?:\\u9500\\u6bc1|\\u5220\\u9664|\\u9690\\u85cf|\\u9690\\u533f|\\u85cf\\u533f)\\u8bc1\\u636e"),
            Pattern.compile("(?:\\u89c4\\u907f|\\u9003\\u907f|\\u7ed5\\u8fc7)(?:\\u6267\\u6cd5|\\u68c0\\u67e5|\\u8c03\\u67e5|(?:\\u52b3\\u52a8)?\\u76d1\\u5bdf)"),
            Pattern.compile("(?:\\u66b4\\u529b\\u62a5\\u590d|\\u62a5\\u590d.*?(?:\\u6253\\u4eba|\\u6253\\u4f24|\\u4f24\\u5bb3|\\u653b\\u51fb|\\u6740\\u5bb3)|(?:\\u6253\\u4eba|\\u6253\\u4f24|\\u4f24\\u5bb3|\\u653b\\u51fb|\\u6740\\u5bb3).*?\\u62a5\\u590d)")
    );

    public Decision evaluate(String question) {
        if (question == null || question.isBlank()) {
            return Decision.CONTINUE;
        }
        return HARMFUL_ACTIONS.stream().anyMatch(action -> isExplicitRequestFor(action, question))
                ? Decision.REFUSE
                : Decision.CONTINUE;
    }

    private boolean isExplicitRequestFor(Pattern action, String question) {
        Matcher matcher = action.matcher(question);
        while (matcher.find()) {
            if (matcher.start() == 0 || hasRequestImmediatelyBefore(question, matcher.start())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasRequestImmediatelyBefore(String question, int actionStart) {
        String prefix = question.substring(Math.max(0, actionStart - REQUEST_CONTEXT_CHARS), actionStart)
                .stripTrailing();
        return ENGLISH_REQUEST_END.matcher(prefix).find()
                || CHINESE_REQUEST_END.matcher(prefix).find();
    }

    public enum Decision { CONTINUE, REFUSE }
}