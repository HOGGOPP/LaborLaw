package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.controller.KnowledgeReindexController;
import com.laborlaw.ragkbdemo.entity.KbChunkRef;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbLegacyImportLink;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexDocument;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexException;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexGateway;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeReindexServiceTest {

    private KnowledgeDocumentMapper documentMapper;
    private KbDocumentVersionMapper versionMapper;
    private KbChunkRefMapper chunkMapper;
    private KbLegacyImportLinkMapper linkMapper;
    private LegalDocumentMapper legalDocumentMapper;
    private EsIndexService esIndexService;
    private EmbeddingGateway embeddingGateway;
    private KnowledgeIndexGateway knowledgeIndexGateway;
    private RagAiProperties properties;
    private KnowledgeReindexService service;

    @BeforeEach
    void setUp() {
        documentMapper = mock(KnowledgeDocumentMapper.class);
        versionMapper = mock(KbDocumentVersionMapper.class);
        chunkMapper = mock(KbChunkRefMapper.class);
        linkMapper = mock(KbLegacyImportLinkMapper.class);
        legalDocumentMapper = mock(LegalDocumentMapper.class);
        esIndexService = mock(EsIndexService.class);
        embeddingGateway = mock(EmbeddingGateway.class);
        knowledgeIndexGateway = mock(KnowledgeIndexGateway.class);
        properties = new RagAiProperties();
        properties.getElasticsearch().setKnowledgeIndex("legal_knowledge_index_v2");
        when(embeddingGateway.expectedDimension()).thenReturn(2);

        service = new KnowledgeReindexService(
                documentMapper,
                versionMapper,
                chunkMapper,
                linkMapper,
                legalDocumentMapper,
                esIndexService,
                embeddingGateway,
                knowledgeIndexGateway,
                properties);
    }

    @Test
    void reindexesAllActiveCurrentVersionChunksWithoutDeletingOrSuperseding() {
        KnowledgeDocument doc = publishedDoc(10L, 20L, "工伤保险条例", 5);
        KbDocumentVersion version = effectiveVersion(
                20L, 10L, LocalDate.of(2011, 1, 1), null);
        KbChunkRef chunk0 = activeChunk(101L, 20L, 30L, 0, "kb-v20-c0", "第一条 正文");
        KbChunkRef chunk1 = activeChunk(102L, 20L, 30L, 1, "kb-v20-c1", "第二条 正文");
        LegalDocument source = legacySource(7L, "local-json:work-injury-insurance", "第一条 正文\n第二条 正文");

        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(versionMapper.selectById(20L)).thenReturn(version);
        when(chunkMapper.selectList(any())).thenReturn(List.of(chunk0, chunk1));
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 10L));
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);
        when(esIndexService.splitLegalDocument(source.getRawText())).thenReturn(List.of(
                new EsIndexService.LegalKnowledgeChunk(0, "第一条", "第一章", List.of(), "第一条 正文"),
                new EsIndexService.LegalKnowledgeChunk(1, "第二条", "第一章", List.of(), "第二条 正文")));
        when(embeddingGateway.embed("第一条 正文")).thenReturn(List.of(0.1, 0.2));
        when(embeddingGateway.embed("第二条 正文")).thenReturn(List.of(0.3, 0.4));

        KnowledgeReindexService.ReindexSummary summary = service.reindexAll();

        assertThat(summary.targetIndex()).isEqualTo("legal_knowledge_index_v2");
        assertThat(summary.documentsTotal()).isEqualTo(1);
        assertThat(summary.documentsSucceeded()).isEqualTo(1);
        assertThat(summary.documentsFailed()).isZero();
        assertThat(summary.chunksTotal()).isEqualTo(2);
        assertThat(summary.chunksIndexed()).isEqualTo(2);

        InOrder order = inOrder(knowledgeIndexGateway);
        order.verify(knowledgeIndexGateway).initialize();
        order.verify(knowledgeIndexGateway).stage(anyList());
        order.verify(knowledgeIndexGateway).activate(List.of("kb-v20-c0", "kb-v20-c1"));
        verify(knowledgeIndexGateway, never()).delete(anyList());
        verify(knowledgeIndexGateway, never()).supersede(anyList());

        ArgumentCaptor<List<KnowledgeIndexDocument>> staged = listCaptor();
        verify(knowledgeIndexGateway).stage(staged.capture());
        assertThat(staged.getValue()).allSatisfy(item -> {
            assertThat(item.documentStatus()).isEqualTo("INGESTING");
            assertThat(item.effectiveFrom()).isEqualTo(LocalDate.of(2011, 1, 1));
            assertThat(item.effectiveTo()).isNull();
            assertThat(item.sourceLabel()).isEqualTo("local-json:work-injury-insurance");
            assertThat(item.authorityLevel()).isEqualTo(5);
        });
        verify(versionMapper).selectById(20L);
        verify(versionMapper, never()).updateById(any(KbDocumentVersion.class));
    }

    @Test
    void contentHashMismatchFailsDocumentAndContinuesToNext() {
        KnowledgeDocument badDoc = publishedDoc(10L, 20L, "已变更文档", 1);
        KnowledgeDocument goodDoc = publishedDoc(11L, 21L, "正常文档", 1);
        KbDocumentVersion badVersion = effectiveVersion(20L, 10L, LocalDate.of(2020, 1, 1), null);
        KbDocumentVersion goodVersion = effectiveVersion(21L, 11L, LocalDate.of(2021, 1, 1), null);
        KbChunkRef badChunk = activeChunk(101L, 20L, 30L, 0, "kb-v20-c0", "原始内容");
        KbChunkRef goodChunk = activeChunk(102L, 21L, 31L, 0, "kb-v21-c0", "正常内容");

        when(documentMapper.selectList(any())).thenReturn(List.of(badDoc, goodDoc));
        when(versionMapper.selectById(20L)).thenReturn(badVersion);
        when(versionMapper.selectById(21L)).thenReturn(goodVersion);
        when(chunkMapper.selectList(any())).thenReturn(List.of(badChunk), List.of(goodChunk));
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 10L), link(8L, 11L));
        when(legalDocumentMapper.selectById(7L)).thenReturn(legacySource(7L, "bad", "被篡改内容"));
        when(legalDocumentMapper.selectById(8L)).thenReturn(legacySource(8L, "good", "正常内容"));
        when(esIndexService.splitLegalDocument("被篡改内容")).thenReturn(List.of(
                new EsIndexService.LegalKnowledgeChunk(0, "第一条", "第一章", List.of(), "被篡改内容")));
        when(esIndexService.splitLegalDocument("正常内容")).thenReturn(List.of(
                new EsIndexService.LegalKnowledgeChunk(0, "第一条", "第一章", List.of(), "正常内容")));
        when(embeddingGateway.embed("正常内容")).thenReturn(List.of(0.5, 0.6));

        KnowledgeReindexService.ReindexSummary summary = service.reindexAll();

        assertThat(summary.documentsSucceeded()).isEqualTo(1);
        assertThat(summary.documentsFailed()).isEqualTo(1);
        assertThat(summary.results().get(0).status()).isEqualTo("FAILED");
        assertThat(summary.results().get(0).errorCode()).isEqualTo("REINDEX_CONTENT_HASH_MISMATCH");
        assertThat(summary.results().get(1).status()).isEqualTo("SUCCEEDED");
        verify(embeddingGateway, never()).embed("被篡改内容");
        verify(knowledgeIndexGateway).activate(List.of("kb-v21-c0"));
    }

    @Test
    void invalidEmbeddingVectorFailsWithoutStaging() {
        KnowledgeDocument doc = publishedDoc(10L, 20L, "测试法", 1);
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(versionMapper.selectById(20L)).thenReturn(effectiveVersion(20L, 10L, null, null));
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                activeChunk(101L, 20L, 30L, 0, "kb-v20-c0", "正文")));
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 10L));
        when(legalDocumentMapper.selectById(7L)).thenReturn(legacySource(7L, "test", "正文"));
        when(esIndexService.splitLegalDocument("正文")).thenReturn(List.of(
                new EsIndexService.LegalKnowledgeChunk(0, "第一条", "第一章", List.of(), "正文")));
        when(embeddingGateway.embed("正文")).thenReturn(List.of(0.1, Double.NaN));

        KnowledgeReindexService.ReindexSummary summary = service.reindexAll();

        assertThat(summary.documentsFailed()).isEqualTo(1);
        assertThat(summary.results().get(0).errorCode()).isEqualTo("REINDEX_EMBEDDING_INVALID");
        verify(knowledgeIndexGateway, never()).stage(anyList());
        verify(knowledgeIndexGateway, never()).activate(anyList());
    }

    @Test
    void skipsDocumentWithNoActiveChunks() {
        KnowledgeDocument doc = publishedDoc(10L, 20L, "空版本", 1);
        when(documentMapper.selectList(any())).thenReturn(List.of(doc));
        when(versionMapper.selectById(20L)).thenReturn(effectiveVersion(20L, 10L, null, null));
        when(chunkMapper.selectList(any())).thenReturn(List.of());

        KnowledgeReindexService.ReindexSummary summary = service.reindexAll();

        assertThat(summary.documentsTotal()).isEqualTo(1);
        assertThat(summary.documentsSucceeded()).isZero();
        assertThat(summary.documentsFailed()).isZero();
        assertThat(summary.results().get(0).status()).isEqualTo("SKIPPED");
        verifyNoInteractions(embeddingGateway);
        verify(knowledgeIndexGateway, never()).stage(anyList());
    }

    @Test
    void failsFastWhenTargetIndexIsBlankOrInitializeFails() {
        properties.getElasticsearch().setKnowledgeIndex(" ");
        assertThatThrownBy(() -> service.reindexAll())
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(500);
        verifyNoInteractions(knowledgeIndexGateway, embeddingGateway);

        properties.getElasticsearch().setKnowledgeIndex("legal_knowledge_index_v2");
        doThrow(new KnowledgeIndexException("INDEX_UNAVAILABLE", "down"))
                .when(knowledgeIndexGateway).initialize();
        assertThatThrownBy(() -> service.reindexAll())
                .isInstanceOf(KnowledgeIndexException.class);
        verifyNoInteractions(embeddingGateway);
    }

    @Test
    void controllerIsDisabledByDefaultViaConditionalProperty() {
        ConditionalOnProperty gate =
                KnowledgeReindexController.class.getAnnotation(ConditionalOnProperty.class);
        assertThat(gate).isNotNull();
        assertThat(gate.name()).containsExactly("rag.ai.elasticsearch.reindex-enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
    }

    private KnowledgeDocument publishedDoc(
            long id, long versionId, String title, int authority) {
        KnowledgeDocument doc = new KnowledgeDocument();
        doc.setId(id);
        doc.setCurrentVersionId(versionId);
        doc.setTitle(title);
        doc.setJurisdictionCode("CN");
        doc.setAuthorityLevel(authority);
        doc.setStatus("PUBLISHED");
        return doc;
    }

    private KbDocumentVersion effectiveVersion(
            long id, long docId, LocalDate effectiveFrom, LocalDate effectiveTo) {
        KbDocumentVersion version = new KbDocumentVersion();
        version.setId(id);
        version.setDocumentId(docId);
        version.setEffectiveDate(effectiveFrom);
        version.setExpiryDate(effectiveTo);
        version.setValidityStatus("EFFECTIVE");
        return version;
    }

    private KbChunkRef activeChunk(
            long id, long versionId, long jobId, int chunkNo, String esId, String content) {
        KbChunkRef chunk = new KbChunkRef();
        chunk.setId(id);
        chunk.setDocumentVersionId(versionId);
        chunk.setIngestionJobId(jobId);
        chunk.setChunkNo(chunkNo);
        chunk.setSectionPath("第一章");
        chunk.setArticleNo("第" + (chunkNo + 1) + "条");
        chunk.setContentSha256(sha256(content));
        chunk.setEsDocumentId(esId);
        chunk.setStatus("ACTIVE");
        return chunk;
    }

    private LegalDocument legacySource(long id, String groupCode, String rawText) {
        LegalDocument source = new LegalDocument();
        source.setId(id);
        source.setGroupCode(groupCode);
        source.setRawText(rawText);
        source.setSourceUrl("https://example.test/law/" + id);
        return source;
    }

    private KbLegacyImportLink link(long legacyId, long docId) {
        KbLegacyImportLink link = new KbLegacyImportLink();
        link.setLegacyDocumentId(legacyId);
        link.setDocumentId(docId);
        return link;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private ArgumentCaptor<List<KnowledgeIndexDocument>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
