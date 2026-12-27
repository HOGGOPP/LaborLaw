package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LexicalQueryBuilderTest {
    private final AgentProperties settings = new AgentProperties();
    private final LexicalQueryBuilder builder = new LexicalQueryBuilder(settings);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void disabledAndShortQuestionsKeepTheOriginalMultiMatchIncludingArticleReferences() {
        String question = "《劳动合同法》第十七条，是否适用？";
        assertLegacyQuery(question.repeat(10));
        settings.setBm25LongQueryEnabled(true);
        assertLegacyQuery(question);
        assertLegacyQuery("问".repeat(79));
    }

    @Test
    void thresholdIsInclusiveAndUnpunctuatedQuestionsStillUseTheCandidatePercentage() {
        settings.setBm25LongQueryEnabled(true);
        String question = "问".repeat(80);
        var clauses = should(question);
        assertThat(clauses.size()).isOne();
        assertThat(clauses.at("/0/multi_match/query").asText()).isEqualTo(question);
        assertThat(clauses.at("/0/multi_match/minimum_should_match").asText()).isEqualTo("30%");
    }

    @Test
    void splitsAtPunctuationWithoutLosingTitlesDatesTimesNegationOrArticleNumbers() {
        settings.setBm25LongQueryEnabled(true);
        settings.setBm25LongQueryThreshold(5);
        settings.setBm25LongQueryMinMatchPercent(42);
        var clauses = should(" 2026.01.02 09:30入职，未签合同；\r\n《劳动合同法》第十七条、"
                + "第82条是否适用？没有收到通知! 第82条是否适用？");
        assertThat(clauses.findValuesAsText("query")).containsExactly(
                "2026.01.02 09:30入职", "未签合同", "《劳动合同法》第十七条", "第82条是否适用", "没有收到通知");
        assertThat(clauses.findValuesAsText("minimum_should_match")).hasSize(5).containsOnly("42%");
        assertThat(clauses.findValuesAsText("value"))
                .containsExactly("第十七条", "第82条", "第八十二条");
        assertThat(clauses.findValues("article_no")).hasSize(3)
                .allSatisfy(term -> assertThat(term.path("boost").asDouble()).isGreaterThan(1));
    }

    @Test
    void preservesTitlePunctuationAndDoesNotMistakeDatesOrDurationsForArticles() {
        settings.setBm25LongQueryEnabled(true);
        settings.setBm25LongQueryThreshold(1);
        var clauses = should("《规定（一、二）》：第17天到期，已超过82个月。");
        assertThat(clauses.findValuesAsText("query")).containsExactly("《规定（一、二）》", "第17天到期", "已超过82个月");
        assertThat(clauses.findValues("term")).isEmpty();
    }

    @Test
    void punctuationAloneNeverBuildsAnEmptyBooleanQuery() {
        settings.setBm25LongQueryEnabled(true);
        settings.setBm25LongQueryThreshold(1);
        assertThat(builder.build("？！，。")).containsKey("multi_match");
    }

    private JsonNode should(String question) {
        JsonNode query = mapper.valueToTree(builder.build(question));
        assertThat(query.at("/bool/minimum_should_match").asInt()).isOne();
        return query.at("/bool/should");
    }

    private void assertLegacyQuery(String question) {
        assertThat(builder.build(question)).isEqualTo(Map.of("multi_match", Map.of(
                "query", question,
                "fields", List.of("content", "source_title", "section", "article_no"),
                "minimum_should_match", "50%")));
    }
}
