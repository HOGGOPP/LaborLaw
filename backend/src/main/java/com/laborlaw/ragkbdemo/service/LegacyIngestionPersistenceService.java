package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.entity.KbChunkRef;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbIngestionJob;
import com.laborlaw.ragkbdemo.entity.KbLegacyImportLink;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyChunkDraft;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionDisposition;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionPreparation;
import com.laborlaw.ragkbdemo.ingestion.PreparedChunkRef;
import com.laborlaw.ragkbdemo.local.LocalKnowledgeManifest;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbIngestionJobMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.support.PublicIdGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
public class LegacyIngestionPersistenceService {

    private static final String JOB_TYPE = "INGEST";
    private static final String JOB_STATUS_RUNNING = "RUNNING";
    private static final String JOB_STATUS_SUCCEEDED = "SUCCEEDED";
    private static final String JOB_STATUS_FAILED = "FAILED";

    private final LegalDocumentMapper legalDocumentMapper;
    private final KnowledgeDocumentMapper documentMapper;
    private final KbDocumentVersionMapper versionMapper;
    private final KbIngestionJobMapper jobMapper;
    private final KbChunkRefMapper chunkMapper;
    private final KbLegacyImportLinkMapper linkMapper;
    private final PublicIdGenerator publicIdGenerator;
    private final RagAiProperties properties;

    public LegacyIngestionPersistenceService(
            LegalDocumentMapper legalDocumentMapper,
            KnowledgeDocumentMapper documentMapper,
            KbDocumentVersionMapper versionMapper,
            KbIngestionJobMapper jobMapper,
            KbChunkRefMapper chunkMapper,
            KbLegacyImportLinkMapper linkMapper,
            PublicIdGenerator publicIdGenerator,
            RagAiProperties properties
    ) {
        this.legalDocumentMapper = legalDocumentMapper;
        this.documentMapper = documentMapper;
        this.versionMapper = versionMapper;
        this.jobMapper = jobMapper;
        this.chunkMapper = chunkMapper;
        this.linkMapper = linkMapper;
        this.publicIdGenerator = publicIdGenerator;
        this.properties = properties;
    }

    @Transactional(
            rollbackFor = Exception.class,
            isolation = Isolation.READ_COMMITTED)
    public LegacyIngestionPreparation prepare(
            long legacyDocumentId,
            String expectedContentHash,
            List<LegacyChunkDraft> chunks
    ) {
        return prepareInternal(
                legacyDocumentId, expectedContentHash, chunks, null);
    }

    @Transactional(
            rollbackFor = Exception.class,
            isolation = Isolation.READ_COMMITTED)
    public LegacyIngestionPreparation prepare(
            long legacyDocumentId,
            String expectedContentHash,
            List<LegacyChunkDraft> chunks,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        return prepareInternal(
                legacyDocumentId, expectedContentHash, chunks, metadata);
    }

    private LegacyIngestionPreparation prepareInternal(
            long legacyDocumentId,
            String expectedContentHash,
            List<LegacyChunkDraft> chunks,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        LegalDocument source = loadAndVerifySourceForUpdate(
                legacyDocumentId, expectedContentHash);
        List<LegacyChunkDraft> drafts = List.copyOf(chunks);
        KnowledgeDocument document = findOrCreateDocument(source);
        KbIngestionJob runningJob = findRunningJobForDocument(
                document.getId());
        if (runningJob != null) {
            KbDocumentVersion runningVersion = requireVersion(
                    runningJob.getDocumentVersionId());
            return preparation(
                    LegacyIngestionDisposition.RETURN_EXISTING,
                    source,
                    document,
                    runningVersion,
                    runningJob,
                    loadPreparedChunks(
                            runningVersion.getId(),
                            runningJob.getId(),
                            drafts),
                    loadPreviousEsDocumentIds(document, runningVersion));
        }
        KbDocumentVersion version = findOrCreateVersion(
                document, source, expectedContentHash, metadata);
        String idempotencyKey = idempotencyKey(
                legacyDocumentId, expectedContentHash);
        KbIngestionJob job = findJob(idempotencyKey);

        if (job != null) {
            List<PreparedChunkRef> preparedChunks =
                    loadPreparedChunks(version.getId(), job.getId(), drafts);
            List<String> previousIds =
                    loadPreviousEsDocumentIds(document, version);
            if (JOB_STATUS_SUCCEEDED.equals(job.getStatus())
                    || JOB_STATUS_RUNNING.equals(job.getStatus())) {
                return preparation(
                        LegacyIngestionDisposition.RETURN_EXISTING,
                        source,
                        document,
                        version,
                        job,
                        preparedChunks,
                        previousIds);
            }
            if (JOB_STATUS_FAILED.equals(job.getStatus())) {
                int nextAttempt =
                        Objects.requireNonNullElse(job.getAttemptNo(), 0) + 1;
                LocalDateTime startedAt = LocalDateTime.now();
                int updated = jobMapper.update(
                        new KbIngestionJob(),
                        new UpdateWrapper<KbIngestionJob>()
                                .eq("id", job.getId())
                                .eq("status", JOB_STATUS_FAILED)
                                .set("status", JOB_STATUS_RUNNING)
                                .set("attempt_no", nextAttempt)
                                .set("chunks_indexed", 0)
                                .set("started_at", startedAt)
                                .set("finished_at", null)
                                .set("error_code", null)
                                .set("error_message", null));
                if (updated != 1) {
                    KbIngestionJob winner = requireCurrentJob(job.getId());
                    if (JOB_STATUS_RUNNING.equals(winner.getStatus())
                            || JOB_STATUS_SUCCEEDED.equals(
                                    winner.getStatus())) {
                        return preparation(
                                LegacyIngestionDisposition.RETURN_EXISTING,
                                source,
                                document,
                                version,
                                winner,
                                preparedChunks,
                                previousIds);
                    }
                    throw new ApiOperationException(
                            409,
                            "\u5bfc\u5165\u4efb\u52a1\u91cd\u8bd5\u72b6\u6001\u5df2\u53d8\u66f4");
                }
                job.setStatus(JOB_STATUS_RUNNING);
                job.setAttemptNo(nextAttempt);
                job.setChunksIndexed(0);
                job.setStartedAt(startedAt);
                job.setFinishedAt(null);
                job.setErrorCode(null);
                job.setErrorMessage(null);
                return preparation(
                        LegacyIngestionDisposition.EXECUTE,
                        source,
                        document,
                        version,
                        job,
                        preparedChunks,
                        previousIds);
            }
            throw new ApiOperationException(
                    409, "\u5f53\u524d\u5bfc\u5165\u4efb\u52a1\u72b6\u6001\u4e0d\u652f\u6301\u6267\u884c");
        }

        KbIngestionJob createdJob = createJob(
                version, idempotencyKey, drafts.size());
        List<PreparedChunkRef> preparedChunks =
                createChunkRefs(version, createdJob, drafts);
        return preparation(
                LegacyIngestionDisposition.EXECUTE,
                source,
                document,
                version,
                createdJob,
                preparedChunks,
                loadPreviousEsDocumentIds(document, version));
    }

    @Transactional(readOnly = true)
    public LegacyIngestionPreparation reloadExisting(
            long legacyDocumentId,
            String expectedContentHash
    ) {
        LegalDocument source = loadAndVerifySource(
                legacyDocumentId, expectedContentHash);
        KbLegacyImportLink link = findLink(legacyDocumentId);
        if (link == null) {
            throw new ApiOperationException(404, "\u5bfc\u5165\u8bb0\u5f55\u4e0d\u5b58\u5728");
        }
        KnowledgeDocument document = requireDocument(link.getDocumentId());
        KbDocumentVersion version = findVersion(
                document.getId(), expectedContentHash);
        if (version == null
                || !expectedContentHash.equals(version.getContentSha256())) {
            throw new ApiOperationException(
                    409, "\u6e90\u6587\u6863\u5185\u5bb9\u5df2\u53d1\u751f\u53d8\u66f4");
        }
        KbIngestionJob job = findJob(idempotencyKey(
                legacyDocumentId, expectedContentHash));
        if (job == null) {
            throw new ApiOperationException(404, "\u5bfc\u5165\u4efb\u52a1\u4e0d\u5b58\u5728");
        }
        return preparation(
                LegacyIngestionDisposition.RETURN_EXISTING,
                source,
                document,
                version,
                job,
                loadPreparedChunks(version.getId(), job.getId(), List.of()),
                loadPreviousEsDocumentIds(document, version));
    }

    @Transactional(
            rollbackFor = Exception.class,
            isolation = Isolation.READ_COMMITTED)
    public LegacyIngestionJobView finalizeSuccess(long jobId) {
        KbIngestionJob job = requireJob(jobId);
        KbDocumentVersion version = requireVersion(job.getDocumentVersionId());
        KnowledgeDocument document = requireDocument(version.getDocumentId());
        LocalDateTime now = LocalDateTime.now();

        int updated = jobMapper.update(
                new KbIngestionJob(),
                new UpdateWrapper<KbIngestionJob>()
                        .eq("id", job.getId())
                        .eq("status", JOB_STATUS_RUNNING)
                        .set("status", JOB_STATUS_SUCCEEDED)
                        .set("chunks_indexed", job.getChunksTotal())
                        .set("finished_at", now)
                        .set("error_code", null)
                        .set("error_message", null));
        if (updated != 1) {
            return toView(requireCurrentJob(jobId), version, document);
        }
        job.setStatus(JOB_STATUS_SUCCEEDED);
        job.setChunksIndexed(job.getChunksTotal());
        job.setFinishedAt(now);
        job.setErrorCode(null);
        job.setErrorMessage(null);

        version.setValidityStatus("EFFECTIVE");
        version.setReviewStatus("APPROVED");
        version.setReviewedAt(now);
        versionMapper.updateById(version);

        Long oldVersionId = document.getCurrentVersionId();
        document.setCurrentVersionId(version.getId());
        document.setStatus("PUBLISHED");
        documentMapper.updateById(document);

        if (oldVersionId != null
                && !oldVersionId.equals(version.getId())) {
            KbChunkRef update = new KbChunkRef();
            update.setStatus("SUPERSEDED");
            chunkMapper.update(
                    update,
                    new LambdaUpdateWrapper<KbChunkRef>()
                            .eq(KbChunkRef::getDocumentVersionId, oldVersionId)
                            .eq(KbChunkRef::getStatus, "ACTIVE"));
            supersedePreviousVersionMetadata(oldVersionId, version);
        }
        return toView(job, version, document);
    }

    private void supersedePreviousVersionMetadata(
            long oldVersionId,
            KbDocumentVersion newVersion
    ) {
        KbDocumentVersion oldVersion = versionMapper.selectById(oldVersionId);
        if (oldVersion == null) {
            return;
        }
        boolean changed = false;
        if ("EFFECTIVE".equals(oldVersion.getValidityStatus())) {
            oldVersion.setValidityStatus("EXPIRED");
            changed = true;
        }
        if (oldVersion.getExpiryDate() == null
                && newVersion.getEffectiveDate() != null
                && oldVersion.getEffectiveDate() != null
                && newVersion.getEffectiveDate().isAfter(
                        oldVersion.getEffectiveDate())) {
            oldVersion.setExpiryDate(
                    newVersion.getEffectiveDate().minusDays(1));
            changed = true;
        }
        if (changed) {
            versionMapper.updateById(oldVersion);
        }
    }

    @Transactional(
            rollbackFor = Exception.class,
            isolation = Isolation.READ_COMMITTED)
    public LegacyIngestionJobView markFailed(
            long jobId,
            int chunksIndexed,
            String errorCode,
            String safeMessage
    ) {
        KbIngestionJob job = requireJob(jobId);
        int chunksTotal = Objects.requireNonNullElse(job.getChunksTotal(), 0);
        int boundedChunks = Math.max(
                0, Math.min(chunksIndexed, chunksTotal));
        LocalDateTime finishedAt = LocalDateTime.now();
        int updated = jobMapper.update(
                new KbIngestionJob(),
                new UpdateWrapper<KbIngestionJob>()
                        .eq("id", job.getId())
                        .eq("status", JOB_STATUS_RUNNING)
                        .set("status", JOB_STATUS_FAILED)
                        .set("chunks_indexed", boundedChunks)
                        .set("error_code", errorCode)
                        .set("error_message", safeMessage)
                        .set("finished_at", finishedAt));

        KbDocumentVersion version = requireVersion(job.getDocumentVersionId());
        KnowledgeDocument document = requireDocument(version.getDocumentId());
        if (updated != 1) {
            return toView(requireCurrentJob(jobId), version, document);
        }
        job.setStatus(JOB_STATUS_FAILED);
        job.setChunksIndexed(boundedChunks);
        job.setErrorCode(errorCode);
        job.setErrorMessage(safeMessage);
        job.setFinishedAt(finishedAt);
        return toView(job, version, document);
    }

    @Transactional(readOnly = true)
    public LegacyIngestionJobView findByJobKey(String jobKey) {
        KbIngestionJob job = jobMapper.selectOne(
                new LambdaQueryWrapper<KbIngestionJob>()
                        .eq(KbIngestionJob::getJobKey, jobKey));
        if (job == null) {
            return null;
        }
        KbDocumentVersion version = requireVersion(job.getDocumentVersionId());
        KnowledgeDocument document = requireDocument(version.getDocumentId());
        return toView(job, version, document);
    }

    private KnowledgeDocument findOrCreateDocument(LegalDocument source) {
        KbLegacyImportLink link = findLink(source.getId());
        if (link != null) {
            return requireDocument(link.getDocumentId());
        }

        String title = normalize(source.getSourceTitle());
        if (title.isEmpty()) {
            throw new ApiOperationException(
                    400, "\u65e7\u6587\u6863\u6807\u9898\u4e0d\u80fd\u4e3a\u7a7a");
        }
        KnowledgeDocument document = new KnowledgeDocument();
        document.setPublicId(publicIdGenerator.nextId());
        document.setTitle(title);
        document.setDocumentType(documentType(source.getDocType()));
        document.setCanonicalSourceUrl(normalizeToNull(source.getSourceUrl()));
        document.setJurisdictionCode("CN");
        document.setScopeText(normalizeToNull(source.getTopicTags()));
        document.setAuthorityLevel(authorityLevel(source.getDocType()));
        document.setStatus("DRAFT");
        document.setLockVersion(0);
        documentMapper.insert(document);

        KbLegacyImportLink createdLink = new KbLegacyImportLink();
        createdLink.setLegacyDocumentId(source.getId());
        createdLink.setDocumentId(document.getId());
        linkMapper.insert(createdLink);
        return document;
    }

    private KbDocumentVersion findOrCreateVersion(
            KnowledgeDocument document,
            LegalDocument source,
            String contentHash,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        KbDocumentVersion version =
                findVersion(document.getId(), contentHash);
        if (version != null) {
            backfillVersionMetadata(version, metadata);
            return version;
        }
        version = new KbDocumentVersion();
        version.setDocumentId(document.getId());
        version.setVersionNo(resolveVersionNo(
                document.getId(), contentHash, metadata));
        version.setSourceUrl(normalizeToNull(source.getSourceUrl()));
        if (metadata != null) {
            version.setPublishedDate(metadata.publishedDate());
            version.setEffectiveDate(metadata.effectiveFrom());
            version.setExpiryDate(metadata.effectiveTo());
        }
        version.setValidityStatus("PENDING");
        version.setReviewStatus("PENDING");
        version.setContentSha256(contentHash);
        version.setLanguageCode("zh-CN");
        versionMapper.insert(version);
        return version;
    }

    private void backfillVersionMetadata(
            KbDocumentVersion version,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        if (metadata == null || metadata.isEmpty()) {
            return;
        }
        boolean changed = false;
        if (metadata.publishedDate() != null
                && !Objects.equals(
                        version.getPublishedDate(), metadata.publishedDate())) {
            version.setPublishedDate(metadata.publishedDate());
            changed = true;
        }
        if (metadata.effectiveFrom() != null
                && !Objects.equals(
                        version.getEffectiveDate(), metadata.effectiveFrom())) {
            version.setEffectiveDate(metadata.effectiveFrom());
            changed = true;
        }
        if (metadata.effectiveTo() != null
                && !Objects.equals(
                        version.getExpiryDate(), metadata.effectiveTo())) {
            version.setExpiryDate(metadata.effectiveTo());
            changed = true;
        }
        if (changed) {
            versionMapper.updateById(version);
        }
    }

    private String resolveVersionNo(
            long documentId,
            String contentHash,
            LocalKnowledgeManifest.VersionMetadata metadata
    ) {
        String label = metadata == null
                ? "" : normalize(metadata.versionLabel());
        if (label.isEmpty()) {
            return "legacy-" + contentHash.substring(0, 12);
        }
        String candidate = truncate(label, 32);
        KbDocumentVersion existing = versionMapper.selectOne(
                new LambdaQueryWrapper<KbDocumentVersion>()
                        .eq(KbDocumentVersion::getDocumentId, documentId)
                        .eq(KbDocumentVersion::getVersionNo, candidate)
                        .last("LIMIT 1"));
        if (existing == null) {
            return candidate;
        }
        String suffix = "-" + contentHash.substring(0, 8);
        return truncate(label, 32 - suffix.length()) + suffix;
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength
                ? value : value.substring(0, maxLength);
    }

    private KbDocumentVersion findVersion(
            long documentId, String contentHash) {
        return versionMapper.selectOne(
                new LambdaQueryWrapper<KbDocumentVersion>()
                        .eq(KbDocumentVersion::getDocumentId, documentId)
                        .eq(KbDocumentVersion::getContentSha256, contentHash));
    }

    private KbIngestionJob createJob(
            KbDocumentVersion version,
            String idempotencyKey,
            int chunksTotal
    ) {
        KbIngestionJob job = new KbIngestionJob();
        job.setJobKey(publicIdGenerator.nextId());
        job.setDocumentVersionId(version.getId());
        job.setJobType(JOB_TYPE);
        job.setStatus(JOB_STATUS_RUNNING);
        job.setAttemptNo(1);
        job.setIdempotencyKey(idempotencyKey);
        job.setParserName("legacy-legal-document");
        job.setChunkStrategy("legacy-law-split");
        job.setEsIndexName(formalIndexName());
        job.setChunksTotal(chunksTotal);
        job.setChunksIndexed(0);
        job.setStartedAt(LocalDateTime.now());
        jobMapper.insert(job);
        return job;
    }

    private List<PreparedChunkRef> createChunkRefs(
            KbDocumentVersion version,
            KbIngestionJob job,
            List<LegacyChunkDraft> drafts
    ) {
        return drafts.stream().map(draft -> {
            String hashPrefix = draft.contentSha256().substring(0, 12);
            String chunkKey = "c" + draft.chunkNo() + ":" + hashPrefix;
            String esDocumentId = "kb-v" + version.getId()
                    + "-c" + draft.chunkNo() + "-" + hashPrefix;

            KbChunkRef chunk = new KbChunkRef();
            chunk.setDocumentVersionId(version.getId());
            chunk.setIngestionJobId(job.getId());
            chunk.setChunkKey(chunkKey);
            chunk.setChunkNo(draft.chunkNo());
            chunk.setSectionPath(normalizeToNull(draft.sectionPath()));
            chunk.setArticleNo(normalizeToNull(draft.articleNo()));
            chunk.setContentSha256(draft.contentSha256());
            chunk.setTokenCount(0);
            chunk.setEsIndexName(formalIndexName());
            chunk.setEsDocumentId(esDocumentId);
            chunk.setStatus("ACTIVE");
            chunkMapper.insert(chunk);
            return preparedChunk(chunk, draft);
        }).toList();
    }

    private List<PreparedChunkRef> loadPreparedChunks(
            long versionId,
            long jobId,
            List<LegacyChunkDraft> drafts
    ) {
        Map<Integer, LegacyChunkDraft> draftsByNo = new HashMap<>();
        for (LegacyChunkDraft draft : drafts) {
            draftsByNo.put(draft.chunkNo(), draft);
        }
        return chunkMapper.selectList(
                        new LambdaQueryWrapper<KbChunkRef>()
                                .eq(KbChunkRef::getDocumentVersionId, versionId)
                                .eq(KbChunkRef::getIngestionJobId, jobId)
                                .eq(KbChunkRef::getStatus, "ACTIVE")
                                .orderByAsc(KbChunkRef::getChunkNo))
                .stream()
                .map(chunk -> preparedChunk(
                        chunk, draftsByNo.get(chunk.getChunkNo())))
                .toList();
    }

    private PreparedChunkRef preparedChunk(
            KbChunkRef chunk, LegacyChunkDraft draft) {
        return new PreparedChunkRef(
                chunk.getId(),
                chunk.getDocumentVersionId(),
                chunk.getIngestionJobId(),
                chunk.getEsDocumentId(),
                draft);
    }

    private List<String> loadPreviousEsDocumentIds(
            KnowledgeDocument document,
            KbDocumentVersion version
    ) {
        Long currentVersionId = document.getCurrentVersionId();
        if (currentVersionId == null
                || currentVersionId.equals(version.getId())) {
            return List.of();
        }
        return chunkMapper.selectList(
                        new LambdaQueryWrapper<KbChunkRef>()
                                .eq(KbChunkRef::getDocumentVersionId,
                                        currentVersionId)
                                .eq(KbChunkRef::getStatus, "ACTIVE")
                                .orderByAsc(KbChunkRef::getChunkNo))
                .stream()
                .map(KbChunkRef::getEsDocumentId)
                .filter(StringUtils::hasText)
                .toList();
    }

    private LegacyIngestionPreparation preparation(
            LegacyIngestionDisposition disposition,
            LegalDocument source,
            KnowledgeDocument document,
            KbDocumentVersion version,
            KbIngestionJob job,
            List<PreparedChunkRef> chunks,
            List<String> previousEsDocumentIds
    ) {
        return new LegacyIngestionPreparation(
                disposition,
                source,
                document,
                version,
                job,
                chunks,
                previousEsDocumentIds);
    }

    private LegacyIngestionJobView toView(
            KbIngestionJob job,
            KbDocumentVersion version,
            KnowledgeDocument document
    ) {
        KbLegacyImportLink link = linkMapper.selectOne(
                new LambdaQueryWrapper<KbLegacyImportLink>()
                        .eq(KbLegacyImportLink::getDocumentId,
                                document.getId()));
        return new LegacyIngestionJobView(
                job.getJobKey(),
                link == null ? null : link.getLegacyDocumentId(),
                document.getId(),
                version.getId(),
                job.getStatus(),
                job.getAttemptNo(),
                job.getChunksTotal(),
                job.getChunksIndexed(),
                job.getErrorCode(),
                job.getCreatedAt(),
                job.getStartedAt(),
                job.getFinishedAt());
    }

    private LegalDocument loadAndVerifySourceForUpdate(
            long legacyDocumentId, String expectedContentHash) {
        LegalDocument source = legalDocumentMapper.selectOne(
                new QueryWrapper<LegalDocument>()
                        .eq("id", legacyDocumentId)
                        .last("FOR UPDATE"));
        return verifySource(source, expectedContentHash);
    }

    private LegalDocument loadAndVerifySource(
            long legacyDocumentId, String expectedContentHash) {
        return verifySource(
                legalDocumentMapper.selectById(legacyDocumentId),
                expectedContentHash);
    }

    private LegalDocument verifySource(
            LegalDocument source, String expectedContentHash) {
        if (source == null) {
            throw new ApiOperationException(404, "\u65e7\u6587\u6863\u4e0d\u5b58\u5728");
        }
        String currentHash = sha256(source.getRawText());
        if (!currentHash.equals(expectedContentHash)) {
            throw new ApiOperationException(
                    409, "\u6e90\u6587\u6863\u5185\u5bb9\u5df2\u53d1\u751f\u53d8\u66f4");
        }
        return source;
    }

    private KbLegacyImportLink findLink(long legacyDocumentId) {
        return linkMapper.selectOne(
                new LambdaQueryWrapper<KbLegacyImportLink>()
                        .eq(KbLegacyImportLink::getLegacyDocumentId,
                                legacyDocumentId));
    }

    private KbIngestionJob findRunningJobForDocument(long documentId) {
        List<Long> versionIds = versionMapper.selectList(
                        new LambdaQueryWrapper<KbDocumentVersion>()
                                .eq(KbDocumentVersion::getDocumentId,
                                        documentId))
                .stream()
                .map(KbDocumentVersion::getId)
                .filter(Objects::nonNull)
                .toList();
        if (versionIds.isEmpty()) {
            return null;
        }
        return jobMapper.selectOne(
                new QueryWrapper<KbIngestionJob>()
                        .in("document_version_id", versionIds)
                        .eq("status", JOB_STATUS_RUNNING)
                        .orderByAsc("id")
                        .last("LIMIT 1"));
    }

    private KbIngestionJob findJob(String idempotencyKey) {
        return jobMapper.selectOne(
                new LambdaQueryWrapper<KbIngestionJob>()
                        .eq(KbIngestionJob::getIdempotencyKey,
                                idempotencyKey));
    }

    private KbIngestionJob requireJob(long jobId) {
        KbIngestionJob job = jobMapper.selectById(jobId);
        if (job == null) {
            throw new ApiOperationException(404, "\u5bfc\u5165\u4efb\u52a1\u4e0d\u5b58\u5728");
        }
        return job;
    }

    private KbIngestionJob requireCurrentJob(long jobId) {
        KbIngestionJob job = jobMapper.selectOne(
                new QueryWrapper<KbIngestionJob>()
                        .eq("id", jobId)
                        .last("FOR UPDATE"));
        if (job == null) {
            throw new ApiOperationException(404, "\u5bfc\u5165\u4efb\u52a1\u4e0d\u5b58\u5728");
        }
        return job;
    }

    private KbDocumentVersion requireVersion(long versionId) {
        KbDocumentVersion version = versionMapper.selectById(versionId);
        if (version == null) {
            throw new ApiOperationException(404, "\u6587\u6863\u7248\u672c\u4e0d\u5b58\u5728");
        }
        return version;
    }

    private KnowledgeDocument requireDocument(long documentId) {
        KnowledgeDocument document =
                documentMapper.selectById(documentId);
        if (document == null) {
            throw new ApiOperationException(404, "\u6b63\u5f0f\u6587\u6863\u4e0d\u5b58\u5728");
        }
        return document;
    }

    private String idempotencyKey(
            long legacyDocumentId, String contentHash) {
        return "legacy-import:" + legacyDocumentId + ":" + contentHash;
    }

    private String formalIndexName() {
        RagAiProperties.Elasticsearch elasticsearch =
                properties.getElasticsearch();
        String index = elasticsearch == null
                ? null : elasticsearch.getKnowledgeIndex();
        if (!StringUtils.hasText(index)) {
            throw new ApiOperationException(
                    500, "\u6b63\u5f0f\u77e5\u8bc6\u7d22\u5f15\u672a\u914d\u7f6e");
        }
        return index.trim();
    }

    private String documentType(String value) {
        String normalized = normalize(value).toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "", "LAW", "LOCAL_LAW", "REGULATION" -> "LAW";
            case "JUDICIAL_INTERPRETATION" ->
                    "JUDICIAL_INTERPRETATION";
            case "POLICY" -> "POLICY";
            default -> throw new ApiOperationException(
                    400, "\u65e7\u6587\u6863\u7c7b\u578b\u4e0d\u652f\u6301\u6b63\u5f0f\u6444\u53d6");
        };
    }

    private int authorityLevel(String value) {
        return switch (normalize(value).toUpperCase(Locale.ROOT)) {
            case "", "LAW" -> 1;
            case "JUDICIAL_INTERPRETATION" -> 2;
            case "LOCAL_LAW" -> 3;
            case "POLICY" -> 4;
            case "REGULATION" -> 5;
            default -> 9;
        };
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

    private String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private String normalizeToNull(String value) {
        String normalized = normalize(value);
        return normalized.isEmpty() ? null : normalized;
    }
}
