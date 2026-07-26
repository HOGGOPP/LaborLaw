package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvidenceContextFactoryTest {

    @Test
    void createsDeterministicNumberedBlocksWithBoundedQuotesAndTrustedHits() {
        QaAskProperties properties = properties(6, 500);
        EvidenceContext context = new EvidenceContextFactory(properties).create(List.of(
                hit(11L, 22L, "abcdefghi"), hit(12L, 23L, "second quote")));

        assertThat(context.blocks()).extracting(EvidenceContext.Block::citationNo)
                .containsExactly(1, 2);
        assertThat(context.blocks().get(0).renderedText())
                .contains("[1]", "chunkRefId=11", "documentVersionId=22", "content=abcdef");
        assertThat(context.blocks().get(0).renderedText()).doesNotContain("abcdefg");
        assertThat(context.hitForCitation(1)).isSameAs(context.blocks().get(0).hit());
        assertThat(context.hitForCitation(1).quote()).isEqualTo("abcdefghi");
        assertThatThrownBy(() -> context.blocks().add(context.blocks().get(0)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void stopsOnlyAtCompleteEvidenceBlockBoundariesWhenContextLimitIsReached() {
        QaAskProperties properties = properties(100, 190);
        EvidenceContext context = new EvidenceContextFactory(properties).create(List.of(
                hit(11L, 22L, "first quote"), hit(12L, 23L, "second quote")));

        assertThat(context.blocks()).hasSize(1);
        assertThat(context.renderedText()).contains("[1]").doesNotContain("[2]");
        assertThat(context.renderedText().length()).isLessThanOrEqualTo(190);
    }

    @Test
    void rejectsNonPositiveTrustedIdentifiers() {
        EvidenceContextFactory factory = new EvidenceContextFactory(properties(100, 500));

        assertThatThrownBy(() -> factory.create(List.of(hit(0L, 22L, "quote"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("chunkRefId must be positive");
        assertThatThrownBy(() -> factory.create(List.of(hit(11L, 0L, "quote"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("documentVersionId must be positive");
    }

    private QaAskProperties properties(int maxQuoteChars, int maxContextChars) {
        QaAskProperties properties = new QaAskProperties();
        properties.setMaxQuoteChars(maxQuoteChars);
        properties.setMaxContextChars(maxContextChars);
        return properties;
    }

    private RagRetrievalHit hit(Long chunkRefId, Long documentVersionId, String quote) {
        return new RagRetrievalHit(chunkRefId, documentVersionId, 0.91,
                "Labor Contract Law", "LAW", "Chapter Two", "Article 19",
                "https://example.test/law", quote, 1, LocalDate.of(2020, 1, 1), null);
    }
}
