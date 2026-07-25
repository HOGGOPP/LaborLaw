package com.laborlaw.ragkbdemo.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionRedactorTest {

    @Test
    void redactsMobileIdentityAndBankCardLikeSequencesWithFixedMarkers() {
        QuestionRedactor redactor = new QuestionRedactor();

        String redacted = redactor.redact("手机13800138000，身份证11010519491231002X，卡6222021234567890123");

        assertThat(redacted).doesNotContain("13800138000", "11010519491231002X", "6222021234567890123");
        assertThat(redacted).contains("[REDACTED_MOBILE]", "[REDACTED_IDENTITY]", "[REDACTED_BANK_CARD]");
    }

    @Test
    void preservesNonSensitiveQuestionTextAndHandlesNull() {
        QuestionRedactor redactor = new QuestionRedactor();

        assertThat(redactor.redact("试用期最长可以约定多久？")).isEqualTo("试用期最长可以约定多久？");
        assertThat(redactor.redact(null)).isEqualTo("");
    }
}
