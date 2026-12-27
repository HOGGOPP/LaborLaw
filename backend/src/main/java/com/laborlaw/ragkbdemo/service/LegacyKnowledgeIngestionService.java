package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbIngestionJob;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyChunkDraft;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionDisposition;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionPreparation;
import com.laborlaw.ragkbdemo.ingestion.LegacyKnowledgeIngestionException;
import com.laborlaw.ragkbdemo.ingestion.PreparedChunkRef;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexDocument;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexException;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexGateway;
import com.laborlaw.ragkbdemo.local.LocalKnowledgeManifest;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class LegacyKnowledgeIngestionService {

    private static final Set<String> EFFECTIVE_STATUSES =
            Set.of("EFFECTIVE", "ACTIVE", "有效", "现行有效");

    private static final String CONFIGURATION =
            "INGESTION_CONFIGURATION_ERROR";
    private static final String EMBEDDING_UNAVAILABLE =
            "INGESTION_EMBEDDING_UNAVAILABLE";
    private static final String SEARCH_UNAVAILABLE =
            "INGESTION_SEARCH_UNAVAILABLE";
    private static final String SEARCH_PROTOCOL =
            "INGESTION_SEARCH_PROTOCOL_ERROR";
    private static final String COMPENSATION_INCOMPLETE =
            "INGESTION_COMPENSATION_INCOMPLETE";
    private static final String PERSISTENCE_FAILURE_MESSAGE =
            "Ingestion persistence operation failed";

    private final LegalDocumentMapper legalDocumentMapper;
    private final EsIndexService esIndexService;
    private final EmbeddingGateway embeddingGateway;
    private final LegacyIngestionPersistenceService persistenceService;
    private final KnowledgeIndexGateway knowledgeIndexGateway;

    public LegacyKnowledgeIngestionService(
            LegalDocumentMapper legalDocumentMapper,
            EsIndexService esIndexService,
            EmbeddingGateway embeddingGateway,
            LegacyIngestionPersistenceService persistenceService,
            KnowledgeIndexGateway knowledgeIndexGateway
    ) {
        this.legalDocumentMapper = legalDocumentMapper;
        this.esIndexService = esIndexService;
        this.embeddingGateway = embeddingGateway;
        this.persistenceService = persistenceService;
        this.knowledgeIndexGateway = knowledgeIndexGateway;
    }

    public LegacyIngestionJobView importLegacy(long legacyDocumentId) {
        return importLegacy(legacyDocumentId, null);
    }

    public LegacyIngestionJobView importLegacy(
            long legacyDocumentId,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        LegalDocument source = legalDocumentMapper.selectById(
                legacyDocumentId);
        validateSource(source);

        List<LegacyChunkDraft> drafts = esIndexService
                .splitLegalDocument(source.getRawText())
                .stream()
                .map(chunk -> new LegacyChunkDraft(
                        chunk.chunkIndex(),
                        chunk.sectionTitle(),
                        chunk.articleNo(),
                        chunk.content(),
                        sha256(chunk.content())))
                .toList();
        if (drafts.isEmpty()) {
            throw new ApiOperationException(
                    400, "旧文档正文无法生成有效分块");
        }

        String contentHash = sha256(source.getRawText());
        LegacyIngestionPreparation preparation;
        try {
            preparation = (metadata == null || metadata.isEmpty())
                    ? persistenceService.prepare(
                            legacyDocumentId, contentHash, drafts)
                    : persistenceService.prepare(
                            legacyDocumentId, contentHash, drafts, metadata);
        } catch (DuplicateKeyException race) {
            preparation = persistenceService.reloadExisting(
                    legacyDocumentId, contentHash);
        }

        if (preparation.disposition()
                == LegacyIngestionDisposition.RETURN_EXISTING) {
            return toView(preparation);
        }
        return execute(preparation);
    }

    public LegacyIngestionJobView getStatus(String jobKey) {
        if (jobKey == null
                || !jobKey.matches("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}")) {
            throw new ApiOperationException(400, "任务标识格式不正确");
        }
        LegacyIngestionJobView view =
                persistenceService.findByJobKey(jobKey);
        if (view == null) {
            throw new ApiOperationException(404, "摄取任务不存在");
        }
        return view;
    }

    private LegacyIngestionJobView execute(
            LegacyIngestionPreparation preparation) {
        List<String> newDocumentIds = preparation.chunks().stream()
                .map(PreparedChunkRef::esDocumentId)
                .toList();
        List<KnowledgeIndexDocument> documents = new ArrayList<>();
        boolean searchPhase = false;
        try {
            for (PreparedChunkRef chunk : preparation.chunks()) {
                List<Double> vector = embeddingGateway.embed(
                        chunk.draft().content());
                documents.add(toIndexDocument(
                        preparation, chunk, vector));
            }

            searchPhase = true;
            knowledgeIndexGateway.initialize();
            knowledgeIndexGateway.stage(documents);
            knowledgeIndexGateway.activate(newDocumentIds);
            knowledgeIndexGateway.supersede(
                    preparation.previousEsDocumentIds());
        } catch (RuntimeException failure) {
            Failure safeFailure = mapFailure(failure, searchPhase);
            throw compensateAndFail(
                    preparation,
                    newDocumentIds,
                    safeFailure.code(),
                    safeFailure.message());
        }

        try {
            return persistenceService.finalizeSuccess(
                    preparation.job().getId());
        } catch (RuntimeException ignored) {
            boolean compensated = compensate(
                    newDocumentIds,
                    preparation.previousEsDocumentIds());
            String code = compensated
                    ? null : COMPENSATION_INCOMPLETE;
            String message = compensated
                    ? PERSISTENCE_FAILURE_MESSAGE
                    : "Ingestion compensation could not be completed";
            LegacyIngestionJobView failedJob = markFailedSafely(
                    preparation.job().getId(), code, message);
            throw new LegacyKnowledgeIngestionException(
                    500, code, message, failedJob);
        }
    }

    private LegacyKnowledgeIngestionException compensateAndFail(
            LegacyIngestionPreparation preparation,
            List<String> newDocumentIds,
            String originalCode,
            String originalMessage) {
        boolean compensated = compensate(
                newDocumentIds,
                preparation.previousEsDocumentIds());
        String code = compensated
                ? originalCode : COMPENSATION_INCOMPLETE;
        String message = compensated
                ? originalMessage : "摄取补偿未完整完成";
        LegacyIngestionJobView failedJob = markFailedSafely(
                preparation.job().getId(), code, message);
        return new LegacyKnowledgeIngestionException(
                503, code, message, failedJob);
    }

    private LegacyIngestionJobView markFailedSafely(
            long jobId, String code, String message) {
        try {
            return persistenceService.markFailed(
                    jobId, 0, code, message);
        } catch (RuntimeException ignored) {
            throw new LegacyKnowledgeIngestionException(
                    500,
                    null,
                    PERSISTENCE_FAILURE_MESSAGE,
                    null);
        }
    }

    private boolean compensate(
            List<String> newDocumentIds,
            List<String> previousDocumentIds) {
        boolean complete = true;
        try {
            knowledgeIndexGateway.delete(newDocumentIds);
        } catch (RuntimeException ignored) {
            complete = false;
        }
        try {
            knowledgeIndexGateway.activate(previousDocumentIds);
        } catch (RuntimeException ignored) {
            complete = false;
        }
        return complete;
    }

    private KnowledgeIndexDocument toIndexDocument(
            LegacyIngestionPreparation preparation,
            PreparedChunkRef chunk,
            List<Double> vector) {
        String title = preparation.document().getTitle();
        String sourceTitle = StringUtils.hasText(title)
                ? title.trim() : "旧版法律文档";
        String groupCode = preparation.source().getGroupCode();
        String sourceLabel = StringUtils.hasText(groupCode)
                ? groupCode.trim() : "legacy-import";
        Integer authority = preparation.document().getAuthorityLevel();
        KbDocumentVersion version = preparation.version();
        LocalDate effectiveFrom = version == null
                ? null : version.getEffectiveDate();
        LocalDate effectiveTo = version == null
                ? null : version.getExpiryDate();
        return new KnowledgeIndexDocument(
                chunk.esDocumentId(),
                chunk.chunkRefId(),
                chunk.documentVersionId(),
                chunk.ingestionJobId(),
                "INGESTING",
                "CN",
                sourceTitle,
                sourceLabel,
                chunk.draft().sectionPath(),
                chunk.draft().articleNo(),
                preparation.source().getSourceUrl(),
                chunk.draft().content(),
                vector,
                authority == null ? 9 : authority,
                effectiveFrom,
                effectiveTo);
    }

    private Failure mapFailure(
            RuntimeException failure, boolean searchPhase) {
        if (failure instanceof RagRetrievalException retrievalFailure) {
            String diagnostic = retrievalFailure.getDiagnosticCode();
            if ("SEARCH_CONFIGURATION_ERROR".equals(diagnostic)
                    || "EMBEDDING_DIMENSION_MISMATCH".equals(diagnostic)) {
                return new Failure(CONFIGURATION, "摄取服务配置错误");
            }
            return new Failure(
                    EMBEDDING_UNAVAILABLE, "向量服务暂时不可用");
        }
        if (failure instanceof KnowledgeIndexException indexFailure) {
            return switch (indexFailure.getDiagnosticCode()) {
                case "INDEX_CONFIGURATION_ERROR" ->
                        new Failure(CONFIGURATION, "摄取服务配置错误");
                case "INDEX_UNAVAILABLE" ->
                        new Failure(SEARCH_UNAVAILABLE,
                                "正式知识索引暂时不可用");
                case "INDEX_PROTOCOL_ERROR" -> new Failure(
                        SEARCH_PROTOCOL, "正式知识索引响应异常");
                default -> new Failure(
                        SEARCH_PROTOCOL, "正式知识索引响应异常");
            };
        }
        return searchPhase
                ? new Failure(SEARCH_PROTOCOL, "正式知识索引响应异常")
                : new Failure(
                        EMBEDDING_UNAVAILABLE, "向量服务暂时不可用");
    }

    private LegacyIngestionJobView toView(
            LegacyIngestionPreparation preparation) {
        KbIngestionJob job = preparation.job();
        return new LegacyIngestionJobView(
                job.getJobKey(),
                preparation.source().getId(),
                preparation.document().getId(),
                preparation.version().getId(),
                job.getStatus(),
                job.getAttemptNo(),
                job.getChunksTotal(),
                job.getChunksIndexed(),
                job.getErrorCode(),
                job.getCreatedAt(),
                job.getStartedAt(),
                job.getFinishedAt());
    }

    private void validateSource(LegalDocument source) {
        if (source == null) {
            throw new ApiOperationException(404, "旧文档不存在");
        }
        if ("disabled".equalsIgnoreCase(normalize(source.getStatus()))) {
            throw new ApiOperationException(400, "旧文档已禁用");
        }
        if (!StringUtils.hasText(source.getSourceTitle())) {
            throw new ApiOperationException(400, "旧文档标题不能为空");
        }
        if (!StringUtils.hasText(source.getRawText())) {
            throw new ApiOperationException(400, "旧文档正文不能为空");
        }
        if (!isEffective(source.getEffectiveStatus())) {
            throw new ApiOperationException(400, "旧文档不处于有效状态");
        }
    }

    private boolean isEffective(String value) {
        String normalized = value == null ? "" : value.trim();
        String comparable = normalized.chars().allMatch(ch -> ch < 128)
                ? normalized.toUpperCase(Locale.ROOT)
                : normalized;
        return EFFECTIVE_STATUSES.contains(comparable);
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(
                            Objects.requireNonNullElse(value, "")
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed to calculate content hash", ex);
        }
    }

    private record Failure(String code, String message) {
    }
}
