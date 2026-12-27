package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.config.AgentProperties;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds only the lexical half of the hybrid search. */
final class LexicalQueryBuilder {
    private static final List<String> FIELDS = List.of("content", "source_title", "section", "article_no");
    // Skip complete book titles and punctuation between digits (dates, times, amounts).
    private static final Pattern BOUNDARY = Pattern.compile(
            "《[^》]*》|[，。！？；、!?;\\r\\n]|(?<!\\d)[.,:：]|[.,:：](?!\\d)");
    private static final String NUMBER = "[零〇一二三四五六七八九十百千万两0-9０-９]+";
    private static final Pattern ARTICLE = Pattern.compile("第\\h*(" + NUMBER + ")\\h*条(之" + NUMBER + ")?");
    private final AgentProperties settings;

    LexicalQueryBuilder(AgentProperties settings) {
        this.settings = settings;
    }

    Map<String, Object> build(String question) {
        if (!settings.isBm25LongQueryEnabled()
                || question.codePointCount(0, question.length()) < settings.getBm25LongQueryThreshold()) {
            return multiMatch(question, 50);
        }
        int percent = settings.getBm25LongQueryMinMatchPercent();
        List<Map<String, Object>> should = new ArrayList<>();
        for (String clause : clauses(question)) {
            if (!clause.isBlank()) should.add(multiMatch(clause, percent));
        }
        if (should.isEmpty()) return multiMatch(question, percent);
        for (String article : articles(question)) {
            should.add(Map.of("term", Map.of("article_no", Map.of("value", article, "boost", 3))));
        }
        return Map.of("bool", Map.of("should", should, "minimum_should_match", 1));
    }

    private Map<String, Object> multiMatch(String text, int percent) {
        return Map.of("multi_match", Map.of(
                "query", text, "fields", FIELDS, "minimum_should_match", percent + "%"));
    }

    private Set<String> clauses(String question) {
        Set<String> result = new LinkedHashSet<>();
        Matcher boundary = BOUNDARY.matcher(question);
        int start = 0;
        while (boundary.find()) {
            if (question.charAt(boundary.start()) == '《') continue;
            result.add(question.substring(start, boundary.start()).strip());
            start = boundary.end();
        }
        result.add(question.substring(start).strip());
        return result;
    }

    private Set<String> articles(String question) {
        Set<String> result = new LinkedHashSet<>();
        Matcher matcher = ARTICLE.matcher(question);
        while (matcher.find()) {
            String number = matcher.group(1);
            String suffix = matcher.group(2) == null ? "" : matcher.group(2);
            result.add("第" + number + "条" + suffix);
            // article_no is a keyword. The formal corpus uses 第八十二条 even for a query like 第82条.
            if (number.matches("[1-9１-９][0-9０-９]{0,3}")) {
                result.add("第" + chineseNumber(number) + "条" + suffix);
            }
        }
        return result;
    }

    private String chineseNumber(String number) {
        StringBuilder result = new StringBuilder();
        boolean pendingZero = false;
        for (int i = 0; i < number.length(); i++) {
            int digit = Character.digit(number.charAt(i), 10);
            int place = number.length() - i - 1;
            if (digit == 0) {
                pendingZero = true;
                continue;
            }
            if (pendingZero) result.append('零');
            pendingZero = false;
            if (!(i == 0 && digit == 1 && place == 1)) result.append("零一二三四五六七八九".charAt(digit));
            if (place > 0) result.append("十百千".charAt(place - 1));
        }
        return result.toString();
    }
}
