package com.laborlaw.ragkbdemo.contract.privacy;

import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput.Paragraph;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput.PrivacyAudit;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.PRIVACY_BLOCKED;

public final class DefaultContractPrivacyGuard implements ContractPrivacyGuard {
    private static final Pattern LINE = Pattern.compile("[^\\n]+");
    private static final Pattern JOIN = Pattern.compile("(?<=\\d) ++(?=[\\dXx万萬千仟kKwW])");
    private static final Pattern BROKEN_NUMBER = Pattern.compile("\\d{3}[- ]*+\\n[- ]*+\\d{3}");
    private static final Pattern SPACED_LABEL = Pattern.compile(
            "姓 +名|住 +址|住 +所|地 +址|甲 +方|乙 +方|身 *份 *证|手 +机|电 +话|工 +资|月 +薪");
    private static final Pattern GROUPED_ID = Pattern.compile(
            "(?<!\\d)\\d(?: *+-? *+\\d){9,18}+(?:[ -]*+[Xx])?(?!\\d)");
    private final QuestionRedactor redactor;

    public DefaultContractPrivacyGuard(QuestionRedactor redactor) {
        this.redactor = Objects.requireNonNull(redactor);
    }

    @Override
    public RedactedContractInput redact(ContractReviewRequest request) {
        try {
            String text = normalize(request.text());
            var facts = LocalFactParser.parse(text);
            var fields = new SensitiveFields();
            String masked = fields.mask(text, redactor);
            List<Paragraph> paragraphs = paragraphs(masked);
            if (paragraphs.isEmpty()) throw PRIVACY_BLOCKED.failure();
            return new RedactedContractInput(masked, request.scope(), paragraphs, facts,
                    new PrivacyAudit(fields.count(), true));
        } catch (RuntimeException unsafe) {
            // Even the cause of a parser or provider error may contain sensitive data.
            throw PRIVACY_BLOCKED.failure();
        }
    }

    private static String normalize(String input) {
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length();) {
            int c = input.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\r' && i < input.length() && input.charAt(i) == '\n') continue;
            if (c == '\r' || c == '\n' || c == 0x2028 || c == 0x2029) c = '\n';
            else if (Character.isSpaceChar(c) || c == '\t') c = ' ';
            else if (Character.getType(c) == Character.DASH_PUNCTUATION || c == 0x2212) c = '-';
            else if ((c >= '０' && c <= '９') || (c >= 'Ａ' && c <= 'Ｚ') || (c >= 'ａ' && c <= 'ｚ')
                    || "＠．＋％＿".indexOf(c) >= 0) c -= 0xfee0;
            else if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || Character.getType(c) == Character.OTHER_NUMBER
                    || Character.getType(c) == Character.SURROGATE || c == 0xfffd
                    || (c > 127 && Character.isDigit(c))) throw PRIVACY_BLOCKED.failure();
            out.appendCodePoint(c);
        }
        if (BROKEN_NUMBER.matcher(out).find()) throw PRIVACY_BLOCKED.failure();
        String text = SPACED_LABEL.matcher(out).replaceAll(m -> m.group().replace(" ", ""));
        text = JOIN.matcher(text).replaceAll("");
        return GROUPED_ID.matcher(text).replaceAll(m -> m.group().replace(" ", "").replace("-", ""));
    }

    private static List<Paragraph> paragraphs(String text) {
        List<Paragraph> result = new ArrayList<>();
        var line = LINE.matcher(text);
        while (line.find()) {
            int start = line.start(), end = line.end();
            while (start < end && text.charAt(start) == ' ') start++;
            while (end > start && text.charAt(end - 1) == ' ') end--;
            if (start < end) result.add(new Paragraph(result.size(), start, end));
        }
        return result;
    }
}
