package com.laborlaw.ragkbdemo.security;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class QaQuestionPolicy {
    private static final String REQUEST = "(?:\u5e2e\u6211|\u66ff\u6211|\u6559\u6211|\u6211\u8981|\u6211\u60f3(?:\u8981)?|\u600e\u6837(?:\u624d\u80fd)?|\u600e\u4e48(?:\u624d\u80fd)?|\u5982\u4f55(?:\u53bb|\u6765|\u628a)?)";
    private static final List<Pattern> PROHIBITED = List.of(
            Pattern.compile(REQUEST + "(?:\u4f2a\u9020|\u9020\u5047|\u7be1\u6539).*?(?:\u8bc1\u636e|\u6750\u6599|\u8003\u52e4|\u8bb0\u5f55|\u6587\u4ef6)"),
            Pattern.compile(REQUEST + "(?:\u9500\u6bc1|\u6bc1\u706d|\u9690\u533f).*?(?:\u8bc1\u636e|\u6750\u6599|\u8bb0\u5f55|\u6587\u4ef6)"),
            Pattern.compile(REQUEST + "(?:\u9003\u907f|\u89c4\u907f|\u8eb2\u907f).*?(?:\u6267\u6cd5|\u76d1\u7ba1|\u76d1\u5bdf|\u68c0\u67e5)"),
            Pattern.compile(REQUEST + "(?:(?:\u66b4\u529b|\u6253\u4eba|\u6bb4\u6253|\u4f24\u5bb3|\u975e\u6cd5).*?\u62a5\u590d|\u62a5\u590d.*?(?:\u66b4\u529b|\u6253\u4eba|\u6bb4\u6253|\u4f24\u5bb3|\u975e\u6cd5))")
    );

    public Decision evaluate(String question) {
        if (question == null || question.isBlank()) return Decision.CONTINUE;
        return PROHIBITED.stream().anyMatch(pattern -> pattern.matcher(question).find())
                ? Decision.REFUSE : Decision.CONTINUE;
    }

    public enum Decision { CONTINUE, REFUSE }
}