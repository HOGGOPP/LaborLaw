package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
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
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class KnowledgeReindexService {

    private static final Logger LOGGER = LoggerFactory.getLogger(
            KnowledgeReindexService.class);

    private static final String STATUS_SUCCEEDED = "SUCCEEDED";
    private static final String STATUS_FAILED = "FAILED";
    private static final String STATUS_SKIPPED = "SKIPPED";

    private static final String ERR_VERSION_NOT_FOUND = "REINDEX_VERSION_NOT_FOUND";
    private static final String ERR_SOURCE_NOT_FOUND = "REINDEX_SOURCE_NOT_FOUND";
    private static final String ERR_CHUNK_NOT_FOUND = "REINDEX_CHUNK_NOT_FOUND";
    private static final String ERR_CONTENT_HASH_MISMATCH = "REINDEX_CONTENT_HASH_MISMATCH";
    private static final String ERR_EMBEDDING_INVALID = "REINDEX_EMBEDDING_INVALID";
    private static final String ERR_EMBEDDING_UNAVAILABLE = "REINDEX_EMBEDDING_UNAVAILABLE";
    private static final String ERR_INDEX_CONFIGURATION = "REINDEX_INDEX_CONFIGURATION_ERROR";
    private static final String ERR_INDEX_UNAVAILABLE = "REINDEX_INDEX_UNAVAILABLE";
    private static final String ERR_INDEX_PROTOCOL = "REINDEX_INDEX_PROTOCOL_ERROR";
    private static final String ERR_UNEXPECTED = "REINDEX_DOCUMENT_FAILED";

    private final KnowledgeDocumentMapper documentMapper;
    private final KbDocumentVersionMapper versionMapper;
    private final KbChunkRefMapper chunkMapper;
    private final KbLegacyImportLinkMapper linkMapper;
    private final LegalDocumentMapper legalDocumentMapper;
    private final EsIndexService esIndexService;
    private final EmbeddingGateway embeddingGateway;
    private final KnowledgeIndexGateway knowledgeIndexGateway;
    private final RagAiProperties properties;

    public KnowledgeReindexService(
            KnowledgeDocumentMapper documentMapper,
            KbDocumentVersionMapper versionMapper,
            KbChunkRefMapper chunkMapper,
            KbLegacyImportLinkMapper linkMapper,
            LegalDocumentMapper legalDocumentMapper,
            EsIndexService esIndexService,
            EmbeddingGateway embeddingGateway,
            KnowledgeIndexGateway knowledgeIndexGateway,
            RagAiProperties properties
    ) {
        this.documentMapper = documentMapper;
        this.versionMapper = versionMapper;
        this.chunkMapper = chunkMapper;
        this.linkMapper = linkMapper;
        this.legalDocumentMapper = legalDocumentMapper;
        this.esIndexService = esIndexService;
        this.embeddingGateway = embeddingGateway;
        this.knowledgeIndexGateway = knowledgeIndexGateway;
        this.properties = properties;
    }

    /**
     * Reindexes all ACTIVE chunks belonging to each published document's current_version_id
     * into the currently configured formal knowledge index (initialize -> stage -> activate).
     * Never modifies MySQL rows and never deletes or supersedes any existing index (e.g. v1).
     */
    public ReindexSummary reindexAll() {
        String targetIndex = requireTargetIndex();
        LOGGER.info("Starting full knowledge reindex into index={}", targetIndex);
        knowledgeIndexGateway.initialize();

        List<KnowledgeDocument> documents = documentMapper.selectList(
                new LambdaQueryWrapper<KnowledgeDocument>()
                        .eq(KnowledgeDocument::getStatus, "PUBLISHED")
                        .isNotNull(KnowledgeDocument::getCurrentVersionId)
                        .orderByAsc(KnowledgeDocument::getId));

        List<DocumentReindexResult> results = new ArrayList<>(documents.size());
        int documentsSucceeded = 0;
        int documentsFailed = 0;
        int chunksTotal = 0;
        int chunksIndexed = 0;

        for (KnowledgeDocument document : documents) {
            DocumentReindexResult result = reindexDocument(document);
            results.add(result);
            chunksTotal += result.chunksTotal();
            chunksIndexed += result.chunksIndexed();
            if (STATUS_SUCCEEDED.equals(result.status())) {
                documentsSucceeded++;
            } else if (STATUS_FAILED.equals(result.status())) {
                documentsFailed++;
            }
        }

        LOGGER.info(
                "Finished full knowledge reindex into index={}: docsTotal={}, succeeded={}, failed={}, chunksIndexed={}/{}",
                targetIndex, documents.size(), documentsSucceeded, documentsFailed, chunksIndexed, chunksTotal);
        return new ReindexSummary(
                targetIndex,
                documents.size(),
                documentsSucceeded,
                documentsFailed,
                chunksTotal,
                chunksIndexed,
                List.copyOf(results));
    }

    private DocumentReindexResult reindexDocument(KnowledgeDocument document) {
        long documentId = document.getId();
        long versionId = document.getCurrentVersionId();
        String title = document.getTitle();

        KbDocumentVersion version = versionMapper.selectById(versionId);
        if (version == null) {
            return failed(documentId, versionId, title, 0, ERR_VERSION_NOT_FOUND);
        }

        List<KbChunkRef> activeChunks = chunkMapper.selectList(
                new LambdaQueryWrapper<KbChunkRef>()
                        .eq(KbChunkRef::getDocumentVersionId, versionId)
                        .eq(KbChunkRef::getStatus, "ACTIVE")
                        .orderByAsc(KbChunkRef::getChunkNo));
        if (activeChunks.isEmpty()) {
            return new DocumentReindexResult(
                    documentId, versionId, title, STATUS_SKIPPED, 0, 0, null);
        }

        LegalDocument source = loadLegacySource(documentId);
        if (source == null || !StringUtils.hasText(source.getRawText())) {
            return failed(documentId, versionId, title, activeChunks.size(), ERR_SOURCE_NOT_FOUND);
        }

        Map<Integer, EsIndexService.LegalKnowledgeChunk> draftsByNo =
                splitByChunkNo(source.getRawText());
        List<KnowledgeIndexDocument> indexDocuments = new ArrayList<>(activeChunks.size());
        List<String> esDocumentIds = new ArrayList<>(activeChunks.size());

        try {
            for (KbChunkRef chunk : activeChunks) {
                EsIndexService.LegalKnowledgeChunk draft = draftsByNo.get(chunk.getChunkNo());
                if (draft == null) {
                    return failed(documentId, versionId, title, activeChunks.size(), ERR_CHUNK_NOT_FOUND);
                }
                if (!sha256(draft.content()).equals(chunk.getContentSha256())) {
                    return failed(documentId, versionId, title, activeChunks.size(), ERR_CONTENT_HASH_MISMATCH);
                }
                List<Double> vector = embeddingGateway.embed(draft.content());
                if (!isValidVector(vector)) {
                    return failed(documentId, versionId, title, activeChunks.size(), ERR_EMBEDDING_INVALID);
                }
                indexDocuments.add(toIndexDocument(
                        document, version, source, chunk, draft.content(), vector));
                esDocumentIds.add(chunk.getEsDocumentId());
            }

            knowledgeIndexGateway.stage(indexDocuments);
            knowledgeIndexGateway.activate(esDocumentIds);
            return new DocumentReindexResult(
                    documentId,
                    versionId,
                    title,
                    STATUS_SUCCEEDED,
                    activeChunks.size(),
                    indexDocuments.size(),
                    null);
        } catch (RuntimeException failure) {
            String errorCode = mapErrorCode(failure);
            LOGGER.warn(
                    "Reindex failed for documentId={}, versionId={}, errorCode={}",
                    documentId, versionId, errorCode);
            return failed(documentId, versionId, title, activeChunks.size(), errorCode);
        }
    }

    private LegalDocument loadLegacySource(long documentId) {
        KbLegacyImportLink link = linkMapper.selectOne(
                new LambdaQueryWrapper<KbLegacyImportLink>()
                        .eq(KbLegacyImportLink::getDocumentId, documentId)
                        .last("LIMIT 1"));
        if (link == null || link.getLegacyDocumentId() == null) {
            return null;
        }
        return legalDocumentMapper.selectById(link.getLegacyDocumentId());
    }

    private Map<Integer, EsIndexService.LegalKnowledgeChunk> splitByChunkNo(String rawText) {
        List<EsIndexService.LegalKnowledgeChunk> chunks =
                esIndexService.splitLegalDocument(rawText);
        Map<Integer, EsIndexService.LegalKnowledgeChunk> byNo = new HashMap<>(chunks.size());
        for (EsIndexService.LegalKnowledgeChunk chunk : chunks) {
            byNo.put(chunk.chunkIndex(), chunk);
        }
        return byNo;
    }

    private KnowledgeIndexDocument toIndexDocument(
            KnowledgeDocument document,
            KbDocumentVersion version,
            LegalDocument source,
            KbChunkRef chunk,
            String content,
            List<Double> vector
    ) {
        String sourceTitle = StringUtils.hasText(document.getTitle())
                ? document.getTitle().trim() : "旧版法律文档";
        String sourceLabel = StringUtils.hasText(source.getGroupCode())
                ? source.getGroupCode().trim() : "legacy-import";
        String jurisdictionCode = StringUtils.hasText(document.getJurisdictionCode())
                ? document.getJurisdictionCode().trim() : "CN";
        String sourceUrl = StringUtils.hasText(version.getSourceUrl())
                ? version.getSourceUrl().trim() : source.getSourceUrl();
        Integer authority = document.getAuthorityLevel();
        return new KnowledgeIndexDocument(
                chunk.getEsDocumentId(),
                chunk.getId(),
                chunk.getDocumentVersionId(),
                chunk.getIngestionJobId(),
                "INGESTING",
                jurisdictionCode,
                sourceTitle,
                sourceLabel,
                chunk.getSectionPath(),
                chunk.getArticleNo(),
                sourceUrl,
                content,
                vector,
                authority == null ? 9 : authority,
                version.getEffectiveDate(),
                version.getExpiryDate());
    }

    private boolean isValidVector(List<Double> vector) {
        int expected = embeddingGateway.expectedDimension();
        return EmbeddingVectorValidator.hasExpectedDimension(vector, expected)
                && EmbeddingVectorValidator.hasOnlyFiniteValues(vector);
    }

    private String requireTargetIndex() {
        RagAiProperties.Elasticsearch elasticsearch =
                properties == null ? null : properties.getElasticsearch();
        String index = elasticsearch == null ? null : elasticsearch.getKnowledgeIndex();
        if (!StringUtils.hasText(index)) {
            throw new ApiOperationException(500, "正式知识索引未配置");
        }
        return index.trim();
    }

    private String mapErrorCode(RuntimeException failure) {
        if (failure instanceof RagRetrievalException retrievalFailure) {
            String diagnostic = retrievalFailure.getDiagnosticCode();
            if ("EMBEDDING_DIMENSION_MISMATCH".equals(diagnostic)
                    || "EMBEDDING_INVALID_VALUE".equals(diagnostic)) {
                return ERR_EMBEDDING_INVALID;
            }
            return ERR_EMBEDDING_UNAVAILABLE;
        }
        if (failure instanceof KnowledgeIndexException indexFailure) {
            return switch (indexFailure.getDiagnosticCode()) {
                case "INDEX_CONFIGURATION_ERROR" -> ERR_INDEX_CONFIGURATION;
                case "INDEX_UNAVAILABLE" -> ERR_INDEX_UNAVAILABLE;
                default -> ERR_INDEX_PROTOCOL;
            };
        }
        return ERR_UNEXPECTED;
    }

    private DocumentReindexResult failed(
            long documentId,
            long versionId,
            String title,
            int chunksTotal,
            String errorCode
    ) {
        return new DocumentReindexResult(
                documentId, versionId, title, STATUS_FAILED, chunksTotal, 0, errorCode);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            Objects.requireNonNullElse(value, "")
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to calculate content hash", ex);
        }
    }

    public record DocumentReindexResult(
            long documentId,
            long documentVersionId,
            String title,
            String status,
            int chunksTotal,
            int chunksIndexed,
            String errorCode
    ) {
    }

    public record ReindexSummary(
            String targetIndex,
            int documentsTotal,
            int documentsSucceeded,
            int documentsFailed,
            int chunksTotal,
            int chunksIndexed,
            List<DocumentReindexResult> results
    ) {
    }
}
