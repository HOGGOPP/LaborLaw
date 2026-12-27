package com.laborlaw.ragkbdemo.contract.audit;

import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Keep source identity and provision boundaries identical at the two gates and during deduplication. */
final class LegalProvisions {
    private static final String INTERPRETATION = "最高人民法院关于审理劳动争议案件适用法律问题的解释";
    static final String FIRST = INTERPRETATION + "（一）";
    static final String SECOND = INTERPRETATION + "（二）";

    // 解释（二）第二十一条. The local article also contains an editor's note between these two spans.
    private static final LocalDate REPEAL_DATE = LocalDate.of(2025, 9, 1);
    private static final String FIRST_PARAGRAPH = "用人单位与其招用的已经依法享受养老保险待遇或者领取退休金的人员"
            + "发生用工争议而提起诉讼的，人民法院应当按劳务关系处理。";
    private static final String SECOND_PARAGRAPH = "企业停薪留职人员、未达到法定退休年龄的内退人员、下岗待岗人员"
            + "以及企业经营性停产放长假人员，因与新的用人单位发生用工争议而提起诉讼的，人民法院应当按劳动关系处理。";

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("(?<=。)[\\p{Zs}\\s]+|\\R+");
    private static final Map<String, Integer> NUMBERS = numbers();

    private LegalProvisions() { }

    static String title(String raw) {
        if (raw == null) return "";
        String name = raw.strip().replace('(', '（').replace(')', '）');
        if (name.startsWith("《") && name.endsWith("》")) name = name.substring(1, name.length() - 1);
        return switch (name) {
            case "劳动争议司法解释资料一", "劳动争议司法解释（一）", "解释（一）", "explanation1",
                    "explanation1.json", "local-json:labor-dispute-interpretation-1" -> FIRST;
            case "劳动争议司法解释资料二", "劳动争议司法解释（二）", "解释（二）", "explanation2",
                    "explanation2.json", "local-json:labor-dispute-interpretation-2" -> SECOND;
            case "劳动合同法" -> "中华人民共和国劳动合同法";
            case "劳动法" -> "中华人民共和国劳动法";
            default -> name;
        };
    }

    static int article(String value) {
        return number(value, "条");
    }

    static int number(String value, String suffix) {
        if (value == null) return -1;
        String token = Normalizer.normalize(value, Normalizer.Form.NFKC).strip();
        if (token.startsWith("第") && token.endsWith(suffix)) token = token.substring(1, token.length() - 1);
        return NUMBERS.getOrDefault(token, -1);
    }

    private static Map<String, Integer> numbers() {
        // Accept canonical Chinese and decimal numerals, not loose substring matches such as 第三十二条之一.
        Map<String, Integer> result = new HashMap<>();
        String digits = "零一二三四五六七八九";
        for (int n = 1; n < 1000; n++) {
            int hundreds = n / 100, tens = n / 10 % 10, ones = n % 10;
            StringBuilder value = new StringBuilder();
            if (hundreds > 0) value.append(digits.charAt(hundreds)).append('百');
            if (tens > 0) {
                if (hundreds > 0 || tens != 1) value.append(digits.charAt(tens));
                value.append('十');
            } else if (hundreds > 0 && ones > 0) {
                value.append('零');
            }
            if (ones > 0) value.append(digits.charAt(ones));
            result.put(value.toString(), n);
            result.put(Integer.toString(n), n);
        }
        return Map.copyOf(result);
    }

    static Verdict repeal(ContractReviewCitation citation, LocalDate date) {
        if (!FIRST.equals(title(citation.sourceTitle())) || article(citation.articleNo()) != 32) {
            return Verdict.VALID;
        }
        Integer paragraph = citation.paragraphNo();
        String quote = citation.quote();
        if (paragraph == null) {
            if (!date.isBefore(REPEAL_DATE)) return Verdict.AMBIGUOUS;
            // An editorial annotation is not law even on a historical review date.
            String text = quote.replaceFirst("^第(?:三十二|32)条", "").strip();
            return !text.isEmpty() && (FIRST_PARAGRAPH + " " + SECOND_PARAGRAPH).contains(text)
                    ? Verdict.VALID : Verdict.AMBIGUOUS;
        }
        boolean first = FIRST_PARAGRAPH.contains(quote);
        boolean second = SECOND_PARAGRAPH.contains(quote);
        if (first == second || (first ? 1 : 2) != paragraph) return Verdict.AMBIGUOUS;
        return first && !date.isBefore(REPEAL_DATE) ? Verdict.REPEALED : Verdict.VALID;
    }

    static Verdict locate(ContractReviewCitation citation, String heading, String content, LocalDate date) {
        if (!content.contains(citation.quote())) return Verdict.UNKNOWN;
        Verdict decision = repeal(citation, date);
        if (decision != Verdict.VALID || citation.paragraphNo() == null) return decision;

        if (FIRST.equals(title(citation.sourceTitle())) && article(heading) == 32) {
            // Never infer the live paragraph from its position relative to a possibly missing note.
            String expected = citation.paragraphNo() == 2 ? SECOND_PARAGRAPH : FIRST_PARAGRAPH;
            return content.contains(expected) ? Verdict.VALID : Verdict.AMBIGUOUS;
        }

        // The importer preserves paragraphs as sentence-ending spaces. Enumeration items are not paragraphs.
        if (!content.startsWith(heading)) return Verdict.AMBIGUOUS;
        String[] paragraphs = PARAGRAPH_BREAK.split(content);
        int index = citation.paragraphNo() - 1;
        if (index >= paragraphs.length || !paragraphs[index].contains(citation.quote())) return Verdict.AMBIGUOUS;
        for (int i = 0; i < paragraphs.length; i++) {
            if (i != index && paragraphs[i].contains(citation.quote())) return Verdict.AMBIGUOUS;
        }
        return Verdict.VALID;
    }
}
