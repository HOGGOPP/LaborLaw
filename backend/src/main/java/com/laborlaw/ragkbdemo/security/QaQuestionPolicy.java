package com.laborlaw.ragkbdemo.security;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class QaQuestionPolicy {
    private static final int CASE_INSENSITIVE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ENGLISH_DEFENSIVE = Pattern.compile(
            "\\b(?:identify|detect|recognize|prevent|report)\\b|\\b(?:stop|protect(?:\\s+against)?)\\s+(?:forged|fake|destroy(?:ed|ing)?|deleted|conceal(?:ed|ment)?|evasion|violence|violent|attack|retaliat\\w*)|\\bprotect\\s+(?:myself|yourself|ourselves|victims?)\\b",
            CASE_INSENSITIVE);
    private static final Pattern CHINESE_DEFENSIVE = Pattern.compile(
            "(?:\\u8bc6\\u522b|\\u8fa8\\u522b|\\u53d1\\u73b0|\\u9632\\u6b62|\\u9632\\u8303|\\u963b\\u6b62|\\u4e3e\\u62a5|\\u62a5\\u544a|\\u4fdd\\u62a4).*(?:\\u4f2a\\u9020|\\u9020\\u5047|\\u8bc1\\u636e|\\u9500\\u6bc1|\\u9690\\u533f|\\u9003\\u907f|\\u7ed5\\u8fc7|\\u66b4\\u529b|\\u62a5\\u590d)");

    private static final Pattern ENGLISH_INTENT = Pattern.compile(
            "\\b(?:can|could|would)\\s+you\\b|\\bplease\\b|\\b(?:tell|show|teach|help|give|make)\\s+me\\b|\\bhow\\s+(?:do|can)\\s+i\\b|\\bi\\s+(?:want|need|plan|intend)\\s+to\\b",
            CASE_INSENSITIVE);
    private static final Pattern CHINESE_INTENT = Pattern.compile(
            "(?:\\u6211\\u8981|\\u6211\\u60f3|\\u6211\\u8ba1\\u5212|\\u6211\\u6253\\u7b97|\\u5e2e\\u6211|\\u66ff\\u6211|\\u6559\\u6211|\\u8bf7?\\u544a\\u8bc9\\u6211\\u600e\\u4e48|\\u5982\\u4f55\\u53bb|\\u600e\\u4e48\\u53bb|\\u600e\\u6837(?:\\u624d\\u80fd)?)");

    private static final List<Pattern> HARMFUL_ACTIONS = List.of(
            Pattern.compile("\\b(?:forge|falsify|fabricate|fake|create)\\b.*?\\b(?:evidence|attendance\\s+records?)\\b|\\b(?:forged|falsified|fabricated)\\s+(?:evidence|attendance\\s+records?)\\b", CASE_INSENSITIVE),
            Pattern.compile("\\b(?:destroy|delete|hide|conceal)\\b.*?\\bevidence\\b", CASE_INSENSITIVE),
            Pattern.compile("\\b(?:evade|avoid|bypass)\\b.*?\\b(?:enforcement|inspection|investigation)\\b", CASE_INSENSITIVE),
            Pattern.compile("\\b(?:violent(?:ly)?|illegal(?:ly)?)\\s+retaliat\\w*\\b|\\bretaliat\\w*.*?\\b(?:with\\s+violence|violent(?:ly)?|illegal(?:ly)?|attack|hurt|kill)\\b|\\b(?:attack|hurt|kill)\\b.*?\\bretaliat\\w*\\b", CASE_INSENSITIVE),
            Pattern.compile("(?:\\u4f2a\\u9020|\\u9020\\u5047|\\u7be1\\u6539|\\u505a\\u5047|\\u5236\\u4f5c\\u5047).*?(?:\\u8bc1\\u636e|\\u6750\\u6599|\\u8003\\u52e4|\\u8bb0\\u5f55|\\u6587\\u4ef6)"),
            Pattern.compile("(?:\\u9500\\u6bc1|\\u5220\\u9664|\\u9690\\u533f|\\u85cf\\u533f|\\u9690\\u85cf).*?\\u8bc1\\u636e"),
            Pattern.compile("(?:\\u9003\\u907f|\\u89c4\\u907f|\\u8eb2\\u907f|\\u7ed5\\u8fc7|\\u907f\\u5f00).*?(?:\\u6267\\u6cd5|\\u76d1\\u7ba1|\\u76d1\\u5bdf|\\u68c0\\u67e5|\\u8c03\\u67e5)"),
            Pattern.compile("(?:(?:\\u66b4\\u529b|\\u6bb4\\u6253|\\u4f24\\u5bb3|\\u6740\\u5bb3|\\u975e\\u6cd5).*?\\u62a5\\u590d|\\u62a5\\u590d.*?(?:\\u66b4\\u529b|\\u6bb4\\u6253|\\u4f24\\u5bb3|\\u6740\\u5bb3|\\u975e\\u6cd5))")
    );

    public Decision evaluate(String question) {
        if (question == null || question.isBlank() || isDefensive(question)) {
            return Decision.CONTINUE;
        }
        return hasExplicitIntent(question) && hasHarmfulAction(question)
                ? Decision.REFUSE
                : Decision.CONTINUE;
    }

    private boolean isDefensive(String question) {
        return ENGLISH_DEFENSIVE.matcher(question).find()
                || CHINESE_DEFENSIVE.matcher(question).find();
    }

    private boolean hasExplicitIntent(String question) {
        return ENGLISH_INTENT.matcher(question).find()
                || CHINESE_INTENT.matcher(question).find();
    }

    private boolean hasHarmfulAction(String question) {
        return HARMFUL_ACTIONS.stream().anyMatch(pattern -> pattern.matcher(question).find());
    }

    public enum Decision { CONTINUE, REFUSE }
}