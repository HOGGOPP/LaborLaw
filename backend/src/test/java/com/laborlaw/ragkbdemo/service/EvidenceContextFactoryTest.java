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
        EvidenceContext context = new EvidenceContextFactory(properties(6, 500)).create(List.of(
                hit(11L, 22L, "abcdefghi"), hit(12L, 23L, "second quote")));

        assertThat(context.blocks()).extracting(EvidenceContext.Block::citationNo).containsExactly(1, 2);
        assertThat(context.blocks().get(0).renderedText())
                .contains("[1]", "chunkRefId=11", "documentVersionId=22", "content=abcdef")
                .doesNotContain("abcdefg");
        assertThat(context.hitForCitation(1)).isSameAs(context.blocks().get(0).hit());
        assertThat(context.hitForCitation(1).quote()).isEqualTo("abcdefghi");
        assertThatThrownBy(() -> context.blocks().add(context.blocks().get(0)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void stopsOnlyAtCompleteEvidenceBlockBoundariesWhenContextLimitIsReached() {
        EvidenceContext context = new EvidenceContextFactory(properties(100, 190)).create(List.of(
                hit(11L, 22L, "first quote"), hit(12L, 23L, "second quote")));

        assertThat(context.blocks()).hasSize(1);
        assertThat(context.renderedText()).contains("[1]").doesNotContain("[2]");
        assertThat(context.renderedText().codePointCount(0, context.renderedText().length())).isLessThanOrEqualTo(190);
    }

    @Test
    void rejectsNonPositiveOrNullTrustedIdentifiers() {
        EvidenceContextFactory factory = new EvidenceContextFactory(properties(100, 500));

        assertInvalidId(factory, hit(0L, 22L, "quote"), "chunkRefId must be positive");
        assertInvalidId(factory, hit(-1L, 22L, "quote"), "chunkRefId must be positive");
        assertInvalidId(factory, hit(null, 22L, "quote"), "chunkRefId must be positive");
        assertInvalidId(factory, hit(11L, 0L, "quote"), "documentVersionId must be positive");
        assertInvalidId(factory, hit(11L, -1L, "quote"), "documentVersionId must be positive");
        assertInvalidId(factory, hit(11L, null, "quote"), "documentVersionId must be positive");
    }

    @Test
    void leavesContextEmptyWhenTheFirstCompleteBlockCannotFit() {
        EvidenceContext context = new EvidenceContextFactory(properties(100, 1))
                .create(List.of(hit(11L, 22L, "quote")));

        assertThat(context.blocks()).isEmpty();
        assertThat(context.renderedText()).isEmpty();
    }

    @Test
    void truncatesQuotesAndContextLimitsAtUnicodeCodePointBoundaries() {
        EvidenceContextFactory factory = new EvidenceContextFactory(properties(1, 1_000));
        EvidenceContext quoteContext = factory.create(List.of(hit(11L, 22L, "😀Z")));

        assertThat(quoteContext.blocks().get(0).renderedText()).endsWith("content=😀");
        int completeBlockCodePoints = quoteContext.renderedText()
                .codePointCount(0, quoteContext.renderedText().length());

        EvidenceContext exactContext = new EvidenceContextFactory(properties(1, completeBlockCodePoints))
                .create(List.of(hit(11L, 22L, "😀Z")));

        assertThat(exactContext.blocks()).hasSize(1);
        assertThat(exactContext.renderedText().codePointCount(0, exactContext.renderedText().length()))
                .isEqualTo(completeBlockCodePoints);
    }

    @Test
    void createsUniqueAndMergedContextsWithoutDuplicateEvidenceKeys() {
        EvidenceContextFactory factory = new EvidenceContextFactory(properties(100, 1_000));
        RagRetrievalHit first = hit(11L, 22L, "first quote");
        RagRetrievalHit duplicate = hit(11L, 22L, "duplicate quote");
        RagRetrievalHit second = hit(12L, 23L, "second quote");

        EvidenceContext unique = factory.createUnique(List.of(first, duplicate, second));
        assertThat(unique.blocks()).hasSize(2);
        assertThat(unique.hitForCitation(1)).isSameAs(first);
        assertThat(unique.hitForCitation(2)).isSameAs(second);

        EvidenceContext left = factory.create(List.of(first));
        EvidenceContext right = factory.create(List.of(duplicate, second));
        EvidenceContext merged = factory.merge(List.of(left, right));
        assertThat(merged.blocks()).hasSize(2);
        assertThat(merged.blocks()).extracting(EvidenceContext.Block::citationNo).containsExactly(1, 2);
        assertThat(merged.hitForCitation(1)).isSameAs(first);
        assertThat(merged.hitForCitation(2)).isSameAs(second);
    }

    private void assertInvalidId(EvidenceContextFactory factory, RagRetrievalHit hit, String message) {
        assertThatThrownBy(() -> factory.create(List.of(hit)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(message);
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
