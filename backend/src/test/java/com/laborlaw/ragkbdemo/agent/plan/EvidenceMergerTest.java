package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvidenceMergerTest {
    private final QaAskProperties qa = new QaAskProperties();
    private final RetrievalProperties retrieval = new RetrievalProperties();

    @Test
    void deduplicatesByChunkIdentityAndNormalizedQuoteIncludingTransitiveLinks() {
        EvidenceMerger merger = new EvidenceMerger(qa, retrieval);
        AgentPlan plan = planOf("i1", "i2", "i3");

        RagRetrievalHit first = hit(1L, 10L, 0.90, 2, "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同。");
        RagRetrievalHit sameChunkDiffQuote = hit(1L, 10L, 0.80, 1, "同分片不同引文内容");
        RagRetrievalHit diffChunkSameNormalizedQuote = hit(2L, 20L, 0.95, 1, "同分片，不同引文 内容！");
        RagRetrievalHit unique = hit(3L, 30L, 0.70, 1, "工伤认定申请应当自事故伤害发生之日起三十日内提出。");

        EvidenceMerger.Merged merged = merger.merge(plan, Map.of(
                "i1", List.of(first),
                "i2", List.of(sameChunkDiffQuote),
                "i3", List.of(diffChunkSameNormalizedQuote, unique)));

        assertThat(merged.hits()).containsExactly(diffChunkSameNormalizedQuote, unique);
        assertThat(merged.coverage().get("i1")).containsExactly(diffChunkSameNormalizedQuote);
        assertThat(merged.coverage().get("i2")).containsExactly(diffChunkSameNormalizedQuote);
        assertThat(merged.coverage().get("i3")).containsExactly(diffChunkSameNormalizedQuote, unique);
        assertThat(merged.hits().get(0).quote()).isEqualTo("同分片，不同引文 内容！");
    }

    @Test
    void reservesOneCoreHitPerSubquestionBeforeStableBackfillRanking() {
        qa.setTopK(3);
        EvidenceMerger merger = new EvidenceMerger(qa, retrieval);
        AgentPlan plan = planOf("i1", "i2", "i3");

        RagRetrievalHit i1Top = hit(10L, 1L, 0.95, 1, "子问一核心证据");
        RagRetrievalHit i1Second = hit(11L, 2L, 0.90, 1, "子问一次优高分证据");
        RagRetrievalHit i2Top = hit(20L, 3L, 0.85, 1, "子问二核心证据");
        RagRetrievalHit i3Top = hit(30L, 4L, 0.60, 1, "子问三低分但必须保留");

        EvidenceMerger.Merged merged = merger.merge(plan, Map.of(
                "i1", List.of(i1Top, i1Second),
                "i2", List.of(i2Top),
                "i3", List.of(i3Top)));

        assertThat(merged.hits()).containsExactly(i1Top, i2Top, i3Top);
        assertThat(merged.coverage().get("i1")).containsExactly(i1Top);
        assertThat(merged.coverage().get("i2")).containsExactly(i2Top);
        assertThat(merged.coverage().get("i3")).containsExactly(i3Top);
    }

    @Test
    void backfillsUsingScoreDescAuthorityAscChunkRefIdAscAndVersionIdAsc() {
        qa.setTopK(5);
        retrieval.setMaxChunksPerVersion(5);
        EvidenceMerger merger = new EvidenceMerger(qa, retrieval);
        AgentPlan plan = planOf("i1");

        RagRetrievalHit best = hit(5L, 1L, 0.90, 2, "最高分");
        RagRetrievalHit higherAuthority = hit(9L, 1L, 0.80, 1, "同分高权威");
        RagRetrievalHit lowerChunkId = hit(2L, 1L, 0.80, 2, "同分同权威较小chunkRefId");
        RagRetrievalHit higherChunkId = hit(3L, 1L, 0.80, 2, "同分同权威较大chunkRefId");
        RagRetrievalHit nullAuthority = hit(1L, 1L, 0.80, null, "同分空权威排后");

        EvidenceMerger.Merged merged = merger.merge(plan, Map.of(
                "i1", List.of(nullAuthority, higherChunkId, lowerChunkId, higherAuthority, best)));

        assertThat(merged.hits()).containsExactly(best, higherAuthority, lowerChunkId, higherChunkId, nullAuthority);
    }

    @Test
    void enforcesMaxChunksPerVersionAndMatchesEvidenceContextFactoryCharBudget() {
        qa.setTopK(5);
        retrieval.setMaxChunksPerVersion(1);
        EvidenceMerger merger = new EvidenceMerger(qa, retrieval);
        AgentPlan plan = planOf("i1", "i2");

        RagRetrievalHit v1First = hit(1L, 100L, 0.95, 1, "版本100最高分");
        RagRetrievalHit v1Second = hit(2L, 100L, 0.90, 1, "版本100第二条应被限制");
        RagRetrievalHit v2Only = hit(3L, 200L, 0.70, 1, "版本200保留");

        EvidenceMerger.Merged merged = merger.merge(plan, Map.of(
                "i1", List.of(v1First, v1Second),
                "i2", List.of(v1Second, v2Only)));

        assertThat(merged.hits()).containsExactly(v1First, v2Only);
        assertThat(merged.coverage().get("i1")).containsExactly(v1First);
        assertThat(merged.coverage().get("i2")).containsExactly(v2Only);

        // Tight char budget with supplementary Unicode code points matches EvidenceContextFactory exactly.
        qa.setMaxQuoteChars(20);
        qa.setMaxContextChars(210);
        retrieval.setMaxChunksPerVersion(3);
        EvidenceMerger budgetMerger = new EvidenceMerger(qa, retrieval);
        RagRetrievalHit emojiFirst = hit(1L, 10L, 0.95, 1, "条文一𠀀𠀁𠀂𠀃𠀄𠀅𠀆𠀇𠀈𠀉超长截断部分忽略");
        RagRetrievalHit secondFits = hit(2L, 20L, 0.85, 1, "短证据二");
        RagRetrievalHit thirdDropped = hit(3L, 30L, 0.75, 1, "第三条超预算被截断");

        EvidenceMerger.Merged budgetMerged = budgetMerger.merge(planOf("i1", "i2", "i3"), Map.of(
                "i1", List.of(emojiFirst),
                "i2", List.of(secondFits),
                "i3", List.of(thirdDropped)));

        EvidenceContext context = new EvidenceContextFactory(qa).create(budgetMerged.hits());
        assertThat(context.blocks()).hasSize(budgetMerged.hits().size());
        assertThat(budgetMerged.coverage().get("i3")).isEmpty();
    }

    @Test
    void skipsBlankOrPunctuationOnlyQuotesAndRejectsInvalidHits() {
        EvidenceMerger merger = new EvidenceMerger(qa, retrieval);
        AgentPlan plan = planOf("i1");

        RagRetrievalHit blank = hit(1L, 1L, 0.9, 1, "   ");
        RagRetrievalHit punctuation = hit(2L, 1L, 0.9, 1, "！？。，");
        RagRetrievalHit valid = hit(3L, 1L, 0.6, 1, "有效条文内容");

        EvidenceMerger.Merged merged = merger.merge(plan, Map.of("i1", List.of(blank, punctuation, valid)));
        assertThat(merged.hits()).containsExactly(valid);

        RagRetrievalHit badChunk = hit(0L, 1L, 0.5, 1, "无效ID");
        assertThatThrownBy(() -> merger.merge(plan, Map.of("i1", List.of(badChunk))))
                .isInstanceOf(IllegalArgumentException.class);
        RagRetrievalHit nanScore = hit(4L, 1L, Double.NaN, 1, "无效分数");
        assertThatThrownBy(() -> merger.merge(plan, Map.of("i1", List.of(nanScore))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static AgentPlan planOf(String... ids) {
        return new AgentPlan(java.util.Arrays.stream(ids)
                .map(id -> new AgentPlan.Item(id, "子问" + id, List.of(), null))
                .toList());
    }

    private static RagRetrievalHit hit(long chunkRefId, long versionId, double score,
                                       Integer authorityLevel, String quote) {
        return new RagRetrievalHit(chunkRefId, versionId, score, "劳动合同法", "法律",
                "第一章", "第八十二条", "https://example.invalid/law", quote, authorityLevel,
                LocalDate.of(2008, 1, 1), null);
    }
}
