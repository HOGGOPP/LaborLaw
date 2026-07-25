package com.laborlaw.ragkbdemo.security;

import org.springframework.stereotype.Component;
import java.util.regex.Pattern;

@Component
public class QuestionRedactor {
    private static final Pattern MOBILE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern IDENTITY = Pattern.compile("(?<![0-9A-Za-z])\\d{17}[0-9Xx](?![0-9A-Za-z])");
    private static final Pattern BANK_CARD = Pattern.compile("(?<!\\d)\\d{16,19}(?!\\d)");
    public String redact(String question) {
        if (question == null) return "";
        String result = IDENTITY.matcher(question).replaceAll("[REDACTED_IDENTITY]");
        result = MOBILE.matcher(result).replaceAll("[REDACTED_MOBILE]");
        return BANK_CARD.matcher(result).replaceAll("[REDACTED_BANK_CARD]");
    }
}
