package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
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
import com.laborlaw.ragkbdemo.local.LocalKnowledgeManifest;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbIngestionJobMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.support.PublicIdGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LegacyIngestionPersistenceServiceTest {

    private LegalDocumentMapper legalDocumentMapper;
    private KnowledgeDocumentMapper documentMapper;
    private KbDocumentVersionMapper versionMapper;
    private KbIngestionJobMapper jobMapper;
    private KbChunkRefMapper chunkMapper;
    private KbLegacyImportLinkMapper linkMapper;
    private PublicIdGenerator publicIdGenerator;
    private LegacyIngestionPersistenceService service;

    @BeforeEach
    void setUp() {
        legalDocumentMapper = mock(LegalDocumentMapper.class);
        documentMapper = mock(KnowledgeDocumentMapper.class);
        versionMapper = mock(KbDocumentVersionMapper.class);
        jobMapper = mock(KbIngestionJobMapper.class);
        chunkMapper = mock(KbChunkRefMapper.class);
        linkMapper = mock(KbLegacyImportLinkMapper.class);
        publicIdGenerator = mock(PublicIdGenerator.class);

        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setKnowledgeIndex("formal-law-v1");
        when(publicIdGenerator.nextId())
                .thenReturn("01AAAAAAAAAAAAAAAAAAAAAAAA", "01BBBBBBBBBBBBBBBBBBBBBBBB");

        service = new LegacyIngestionPersistenceService(
                legalDocumentMapper,
                documentMapper,
                versionMapper,
                jobMapper,
                chunkMapper,
                linkMapper,
                publicIdGenerator,
                properties);
    }

    @Test
    void firstPreparationCreatesDraftFormalRowsAndRunningJob() {
        LegalDocument source = eligibleSource(7L, "\u7b2c\u4e00\u6761\u6b63\u6587");
        String contentHash = sha256(source.getRawText());
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(null);
        assignCreatedIds();

        LegacyIngestionPreparation result = service.prepare(
                7L, contentHash, drafts());

        assertThat(result.disposition())
                .isEqualTo(LegacyIngestionDisposition.EXECUTE);
        assertThat(result.document().getStatus()).isEqualTo("DRAFT");
        assertThat(result.version().getValidityStatus()).isEqualTo("PENDING");
        assertThat(result.version().getReviewStatus()).isEqualTo("PENDING");
        assertThat(result.job().getStatus()).isEqualTo("RUNNING");
        assertThat(result.chunks()).hasSize(2);

        ArgumentCaptor<KnowledgeDocument> documentCaptor =
                ArgumentCaptor.forClass(KnowledgeDocument.class);
        verify(documentMapper).insert(documentCaptor.capture());
        KnowledgeDocument document = documentCaptor.getValue();
        assertThat(document.getStatus()).isEqualTo("DRAFT");
        assertThat(document.getDocumentType()).isEqualTo("LAW");
        assertThat(document.getAuthorityLevel()).isEqualTo(3);

        ArgumentCaptor<KbDocumentVersion> versionCaptor =
                ArgumentCaptor.forClass(KbDocumentVersion.class);
        verify(versionMapper).insert(versionCaptor.capture());
        KbDocumentVersion version = versionCaptor.getValue();
        assertThat(version.getDocumentId()).isEqualTo(21L);
        assertThat(version.getVersionNo())
                .isEqualTo("legacy-" + contentHash.substring(0, 12));
        assertThat(version.getValidityStatus()).isEqualTo("PENDING");
        assertThat(version.getReviewStatus()).isEqualTo("PENDING");

        ArgumentCaptor<KbIngestionJob> jobCaptor =
                ArgumentCaptor.forClass(KbIngestionJob.class);
        verify(jobMapper).insert(jobCaptor.capture());
        KbIngestionJob job = jobCaptor.getValue();
        assertThat(job.getStatus()).isEqualTo("RUNNING");
        assertThat(job.getIdempotencyKey())
                .isEqualTo("legacy-import:7:" + contentHash);
        assertThat(job.getEsIndexName()).isEqualTo("formal-law-v1");

        ArgumentCaptor<KbChunkRef> chunkCaptor =
                ArgumentCaptor.forClass(KbChunkRef.class);
        verify(chunkMapper, org.mockito.Mockito.times(2))
                .insert(chunkCaptor.capture());
        KbChunkRef first = chunkCaptor.getAllValues().get(0);
        String chunkHash = drafts().get(0).contentSha256();
        assertThat(first.getEsDocumentId())
                .isEqualTo("kb-v22-c0-" + chunkHash.substring(0, 12));
        assertThat(first.getStatus()).isEqualTo("ACTIVE");
        assertThat(first.getTokenCount()).isZero();
        assertThat(first.getEsIndexName()).isEqualTo("formal-law-v1");
    }

    @Test
    void preparationWithMetadataWritesDatesAndVersionLabel() {
        LegalDocument source = eligibleSource(7L, "\u7b2c\u4e00\u6761\u6b63\u6587");
        String contentHash = sha256(source.getRawText());
        LocalKnowledgeManifest.VersionMetadata metadata =
                new LocalKnowledgeManifest.VersionMetadata(
                        "2010-rev",
                        LocalDate.of(2010, 12, 20),
                        LocalDate.of(2011, 1, 1),
                        null);
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(null);
        assignCreatedIds();

        service.prepare(7L, contentHash, drafts(), metadata);

        ArgumentCaptor<KbDocumentVersion> versionCaptor =
                ArgumentCaptor.forClass(KbDocumentVersion.class);
        verify(versionMapper).insert(versionCaptor.capture());
        KbDocumentVersion version = versionCaptor.getValue();
        assertThat(version.getVersionNo()).isEqualTo("2010-rev");
        assertThat(version.getPublishedDate())
                .isEqualTo(LocalDate.of(2010, 12, 20));
        assertThat(version.getEffectiveDate())
                .isEqualTo(LocalDate.of(2011, 1, 1));
        assertThat(version.getExpiryDate()).isNull();
    }

    @Test
    void versionLabelCollisionDisambiguatesWithHashSuffix() {
        LegalDocument source = eligibleSource(7L, "\u65b0\u5185\u5bb9");
        String contentHash = sha256(source.getRawText());
        LocalKnowledgeManifest.VersionMetadata metadata =
                new LocalKnowledgeManifest.VersionMetadata(
                        "2010-rev",
                        LocalDate.of(2010, 12, 20),
                        LocalDate.of(2011, 1, 1),
                        null);
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));
        when(documentMapper.selectById(21L)).thenReturn(formalDocument(21L, 20L));
        when(versionMapper.selectOne(any())).thenReturn(null, version(20L, 21L, sha256("other")));
        when(versionMapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> {
            ((KbDocumentVersion) invocation.getArgument(0)).setId(22L);
            return 1;
        }).when(versionMapper).insert(any(KbDocumentVersion.class));
        doAnswer(invocation -> {
            ((KbIngestionJob) invocation.getArgument(0)).setId(33L);
            return 1;
        }).when(jobMapper).insert(any(KbIngestionJob.class));
        AtomicLong chunkIds = new AtomicLong(10L);
        doAnswer(invocation -> {
            ((KbChunkRef) invocation.getArgument(0)).setId(chunkIds.incrementAndGet());
            return 1;
        }).when(chunkMapper).insert(any(KbChunkRef.class));

        service.prepare(7L, contentHash, drafts(), metadata);

        ArgumentCaptor<KbDocumentVersion> versionCaptor =
                ArgumentCaptor.forClass(KbDocumentVersion.class);
        verify(versionMapper).insert(versionCaptor.capture());
        assertThat(versionCaptor.getValue().getVersionNo())
                .isEqualTo("2010-rev-" + contentHash.substring(0, 8));
    }

    @Test
    void unchangedSucceededPreparationBackfillsVersionDatesWhileReturningExisting() {
        ExistingRows rows = stubExisting("SUCCEEDED");
        KbDocumentVersion existingVersion = version(22L, 21L, rows.contentHash());
        when(versionMapper.selectOne(any())).thenReturn(existingVersion);
        LocalKnowledgeManifest.VersionMetadata metadata =
                new LocalKnowledgeManifest.VersionMetadata(
                        "2010-rev",
                        LocalDate.of(2010, 12, 20),
                        LocalDate.of(2011, 1, 1),
                        null);

        LegacyIngestionPreparation existing = service.prepare(
                7L, rows.contentHash(), drafts(), metadata);

        assertThat(existing.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        assertThat(existingVersion.getPublishedDate())
                .isEqualTo(LocalDate.of(2010, 12, 20));
        assertThat(existingVersion.getEffectiveDate())
                .isEqualTo(LocalDate.of(2011, 1, 1));
        verify(versionMapper).updateById(existingVersion);
        verify(jobMapper, never()).updateById(any(KbIngestionJob.class));
    }

    @Test
    void finalizationExpiresPreviousEffectiveVersionAndSetsExpiryDate() {
        KbIngestionJob job = job(33L, 22L, "RUNNING");
        KbDocumentVersion newVersion = version(22L, 21L, sha256("\u65b0\u6b63\u6587"));
        newVersion.setEffectiveDate(LocalDate.of(2011, 1, 1));
        KbDocumentVersion oldVersion = version(20L, 21L, sha256("\u65e7\u6b63\u6587"));
        oldVersion.setValidityStatus("EFFECTIVE");
        oldVersion.setEffectiveDate(LocalDate.of(2004, 1, 1));
        KnowledgeDocument document = formalDocument(21L, 20L);
        when(jobMapper.selectById(33L)).thenReturn(job);
        when(versionMapper.selectById(22L)).thenReturn(newVersion);
        when(versionMapper.selectById(20L)).thenReturn(oldVersion);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));
        when(jobMapper.update(any(KbIngestionJob.class), any())).thenReturn(1);

        service.finalizeSuccess(33L);

        assertThat(oldVersion.getValidityStatus()).isEqualTo("EXPIRED");
        assertThat(oldVersion.getExpiryDate()).isEqualTo(LocalDate.of(2010, 12, 31));
        verify(versionMapper).updateById(oldVersion);
    }

    @Test
    void unchangedSucceededPreparationReturnsExistingRows() {
        ExistingRows rows = stubExisting("SUCCEEDED");

        LegacyIngestionPreparation existing = service.prepare(
                7L, rows.contentHash(), drafts());

        assertThat(existing.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        assertThat(existing.job()).isSameAs(rows.job());
        verify(jobMapper, never()).updateById(any(KbIngestionJob.class));
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void unchangedRunningPreparationReturnsExistingRows() {
        ExistingRows rows = stubExisting("RUNNING");

        LegacyIngestionPreparation existing = service.prepare(
                7L, rows.contentHash(), drafts());

        assertThat(existing.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        assertThat(existing.job().getStatus()).isEqualTo("RUNNING");
        verify(jobMapper, never()).updateById(any(KbIngestionJob.class));
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void failedPreparationRetriesSameJobAndChunks() {
        ExistingRows rows = stubExisting("FAILED");
        rows.job().setAttemptNo(1);
        rows.job().setChunksIndexed(1);
        rows.job().setErrorCode("INGESTION_SEARCH_UNAVAILABLE");
        rows.job().setErrorMessage("\u6b63\u5f0f\u77e5\u8bc6\u7d22\u5f15\u6682\u65f6\u4e0d\u53ef\u7528");
        rows.job().setFinishedAt(LocalDateTime.now().minusMinutes(1));
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(1);

        LegacyIngestionPreparation retried = service.prepare(
                7L, rows.contentHash(), drafts());

        assertThat(retried.disposition())
                .isEqualTo(LegacyIngestionDisposition.EXECUTE);
        assertThat(retried.job().getAttemptNo()).isEqualTo(2);
        assertThat(retried.job().getStatus()).isEqualTo("RUNNING");
        assertThat(retried.job().getChunksIndexed()).isZero();
        assertThat(retried.job().getErrorCode()).isNull();
        assertThat(retried.job().getErrorMessage()).isNull();
        assertThat(retried.job().getFinishedAt()).isNull();
        assertThat(retried.chunks()).hasSize(2);
        ArgumentCaptor<UpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(jobMapper).update(
                any(KbIngestionJob.class), updateCaptor.capture());
        assertThat(updateCaptor.getValue().getSqlSet())
                .contains("error_code", "error_message", "finished_at");
        assertThat(updateCaptor.getValue().getParamNameValuePairs().values())
                .anyMatch(value -> value == null);
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void concurrentFailedRetryLoserReturnsRunningWinner() {
        ExistingRows rows = stubExisting("FAILED");
        KbIngestionJob winningJob = job(33L, 22L, "RUNNING");
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(0);
        when(jobMapper.selectOne(any()))
                .thenReturn(rows.job(), winningJob);

        LegacyIngestionPreparation result = service.prepare(
                7L, rows.contentHash(), drafts());

        assertThat(result.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        assertThat(result.job()).isSameAs(winningJob);
        ArgumentCaptor<Wrapper> queryCaptor =
                ArgumentCaptor.forClass(Wrapper.class);
        verify(jobMapper, times(2)).selectOne(queryCaptor.capture());
        assertThat(queryCaptor.getAllValues().get(1).getSqlSegment()
                .toUpperCase(Locale.ROOT))
                .contains("FOR UPDATE");
        verify(jobMapper, never()).selectById(33L);
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void changedContentCreatesVersionUnderExistingFormalDocument() {
        LegalDocument source = eligibleSource(7L, "\u5df2\u53d8\u66f4\u7684\u6b63\u6587");
        String changedHash = sha256(source.getRawText());
        KnowledgeDocument document = formalDocument(21L, 20L);
        KbLegacyImportLink existingLink = link(7L, 21L);
        KbChunkRef oldChunk = chunk(9L, 20L, 19L, "old-es-id", drafts().get(0));
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(existingLink);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(null);
        when(chunkMapper.selectList(any())).thenReturn(List.of(oldChunk));
        doAnswer(invocation -> {
            ((KbDocumentVersion) invocation.getArgument(0)).setId(22L);
            return 1;
        }).when(versionMapper).insert(any(KbDocumentVersion.class));
        doAnswer(invocation -> {
            ((KbIngestionJob) invocation.getArgument(0)).setId(33L);
            return 1;
        }).when(jobMapper).insert(any(KbIngestionJob.class));
        AtomicLong chunkIds = new AtomicLong(10L);
        doAnswer(invocation -> {
            ((KbChunkRef) invocation.getArgument(0)).setId(chunkIds.incrementAndGet());
            return 1;
        }).when(chunkMapper).insert(any(KbChunkRef.class));

        LegacyIngestionPreparation changed = service.prepare(
                7L, changedHash, drafts());

        assertThat(changed.version().getDocumentId())
                .isEqualTo(existingLink.getDocumentId());
        assertThat(changed.previousEsDocumentIds())
                .containsExactly("old-es-id");
        verify(documentMapper, never()).insert(any(KnowledgeDocument.class));
        verify(linkMapper, never()).insert(any(KbLegacyImportLink.class));
    }

    @Test
    void changedContentReturnsExistingRunningJobAfterLockingLegacyDocument() {
        LegalDocument changedSource =
                eligibleSource(7L, "\u5df2\u53d8\u66f4\u7684\u6b63\u6587");
        String changedHash = sha256(changedSource.getRawText());
        String runningHash = sha256("\u4e0a\u4e00\u7248\u6b63\u6587");
        KnowledgeDocument document = formalDocument(21L, 20L);
        KbDocumentVersion runningVersion = version(22L, 21L, runningHash);
        KbIngestionJob runningJob = job(33L, 22L, "RUNNING");
        when(legalDocumentMapper.selectOne(any())).thenReturn(changedSource);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(versionMapper.selectList(any()))
                .thenReturn(List.of(runningVersion));
        when(versionMapper.selectById(22L)).thenReturn(runningVersion);
        when(jobMapper.selectOne(any())).thenReturn(runningJob);
        when(chunkMapper.selectList(any())).thenReturn(
                List.of(chunk(
                        11L,
                        22L,
                        33L,
                        "running-es-id",
                        drafts().get(0))),
                List.of(chunk(
                        9L,
                        20L,
                        19L,
                        "previous-es-id",
                        drafts().get(0))));

        LegacyIngestionPreparation result = service.prepare(
                7L, changedHash, drafts());

        assertThat(result.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        assertThat(result.job()).isSameAs(runningJob);
        assertThat(result.version()).isSameAs(runningVersion);
        assertThat(result.previousEsDocumentIds())
                .containsExactly("previous-es-id");

        InOrder order = inOrder(
                legalDocumentMapper, versionMapper, jobMapper);
        order.verify(legalDocumentMapper).selectOne(argThat(wrapper ->
                wrapper.getSqlSegment()
                        .toUpperCase(Locale.ROOT)
                        .contains("FOR UPDATE")));
        order.verify(versionMapper).selectList(any());
        order.verify(jobMapper).selectOne(argThat(wrapper ->
                wrapper.getSqlSegment()
                        .toUpperCase(Locale.ROOT)
                        .contains("STATUS")));

        verify(versionMapper, never()).insert(any(KbDocumentVersion.class));
        verify(jobMapper, never()).insert(any(KbIngestionJob.class));
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void changedSourceHashIsRejectedBeforeAnyFormalWrite() {
        LegalDocument source = eligibleSource(7L, "\u5df2\u53d8\u66f4\u7684\u6b63\u6587");
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);

        assertThatThrownBy(() -> service.prepare(
                7L, sha256("\u539f\u59cb\u6b63\u6587"), drafts()))
                .isInstanceOfSatisfying(ApiOperationException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(409));

        verify(documentMapper, never()).insert(any(KnowledgeDocument.class));
        verify(versionMapper, never()).insert(any(KbDocumentVersion.class));
        verify(jobMapper, never()).insert(any(KbIngestionJob.class));
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void successfulFinalizationPublishesNewVersionAndSupersedesOldChunks() {
        KbIngestionJob job = job(33L, 22L, "RUNNING");
        KbDocumentVersion version = version(22L, 21L, sha256("\u65b0\u6b63\u6587"));
        KnowledgeDocument document = formalDocument(21L, 20L);
        KbLegacyImportLink link = link(7L, 21L);
        when(jobMapper.selectById(33L)).thenReturn(job);
        when(versionMapper.selectById(22L)).thenReturn(version);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(linkMapper.selectOne(any())).thenReturn(link);
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(1);

        LegacyIngestionJobView finalized = service.finalizeSuccess(33L);

        assertThat(finalized.status()).isEqualTo("SUCCEEDED");
        assertThat(job.getChunksIndexed()).isEqualTo(job.getChunksTotal());
        assertThat(version.getValidityStatus()).isEqualTo("EFFECTIVE");
        assertThat(version.getReviewStatus()).isEqualTo("APPROVED");
        assertThat(document.getCurrentVersionId()).isEqualTo(22L);
        assertThat(document.getStatus()).isEqualTo("PUBLISHED");
        ArgumentCaptor<UpdateWrapper> updateCaptor =
                ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(jobMapper).update(
                any(KbIngestionJob.class), updateCaptor.capture());
        assertThat(updateCaptor.getValue().getSqlSet())
                .contains("error_code", "error_message");
        verify(versionMapper).updateById(version);
        verify(documentMapper).updateById(document);
        verify(chunkMapper).update(any(), any());
    }

    @Test
    void finalizationCasLoserDoesNotPublishAfterWinnerFailed() {
        KbIngestionJob running = job(33L, 22L, "RUNNING");
        KbIngestionJob failedWinner = job(33L, 22L, "FAILED");
        KbDocumentVersion version = version(22L, 21L, sha256("\u6b63\u6587"));
        KnowledgeDocument document = formalDocument(21L, 20L);
        when(jobMapper.selectById(33L)).thenReturn(running);
        when(jobMapper.selectOne(any())).thenReturn(failedWinner);
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(0);
        when(versionMapper.selectById(22L)).thenReturn(version);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));

        LegacyIngestionJobView result = service.finalizeSuccess(33L);

        assertThat(result.status()).isEqualTo("FAILED");
        verify(jobMapper).selectOne(argThat(wrapper ->
                wrapper.getSqlSegment()
                        .toUpperCase(Locale.ROOT)
                        .contains("FOR UPDATE")));
        verify(versionMapper, never()).updateById(any(KbDocumentVersion.class));
        verify(documentMapper, never()).updateById(any(KnowledgeDocument.class));
        verify(chunkMapper, never()).update(any(), any());
    }

    @Test
    void uniqueKeyRacePropagatesThenReloadReadsWinningRowsWithoutWrites() {
        LegalDocument source = eligibleSource(7L, "\u7b2c\u4e00\u6761\u6b63\u6587");
        String hash = sha256(source.getRawText());
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(null);
        doAnswer(invocation -> {
            ((KnowledgeDocument) invocation.getArgument(0)).setId(21L);
            return 1;
        }).when(documentMapper).insert(any(KnowledgeDocument.class));
        when(linkMapper.insert(any(KbLegacyImportLink.class)))
                .thenThrow(new DuplicateKeyException("simulated unique race"));
        RecordingTransactionManager transactionManager =
                new RecordingTransactionManager();
        ProxyFactory proxyFactory = new ProxyFactory(service);
        proxyFactory.addAdvice(new TransactionInterceptor(
                transactionManager,
                new AnnotationTransactionAttributeSource()));
        LegacyIngestionPersistenceService transactionalService =
                (LegacyIngestionPersistenceService) proxyFactory.getProxy();

        assertThatThrownBy(() -> transactionalService.prepare(
                7L, hash, drafts()))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(transactionManager.rolledBack).isTrue();
        assertThat(transactionManager.committed).isFalse();

        KbLegacyImportLink winningLink = link(7L, 21L);
        KnowledgeDocument winningDocument = formalDocument(21L, 22L);
        KbDocumentVersion winningVersion = version(22L, 21L, hash);
        KbIngestionJob winningJob = job(33L, 22L, "RUNNING");
        when(linkMapper.selectOne(any())).thenReturn(winningLink);
        when(documentMapper.selectById(21L)).thenReturn(winningDocument);
        when(versionMapper.selectOne(any())).thenReturn(winningVersion);
        when(jobMapper.selectOne(any())).thenReturn(winningJob);
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(11L, 22L, 33L, "new-es-id", drafts().get(0))));

        LegacyIngestionPreparation reloaded =
                service.reloadExisting(7L, hash);

        assertThat(reloaded.job().getId()).isEqualTo(winningJob.getId());
        assertThat(reloaded.disposition())
                .isEqualTo(LegacyIngestionDisposition.RETURN_EXISTING);
        verify(versionMapper, never()).insert(any(KbDocumentVersion.class));
        verify(jobMapper, never()).insert(any(KbIngestionJob.class));
        verify(chunkMapper, never()).insert(any(KbChunkRef.class));
    }

    @Test
    void failurePersistenceBoundsCountAndStoresOnlySafeMessage() {
        KbIngestionJob job = job(33L, 22L, "RUNNING");
        KbDocumentVersion version = version(22L, 21L, sha256("\u6b63\u6587"));
        KnowledgeDocument document = formalDocument(21L, null);
        when(jobMapper.selectById(33L)).thenReturn(job);
        when(versionMapper.selectById(22L)).thenReturn(version);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(1);

        LegacyIngestionJobView failed = service.markFailed(
                33L,
                99,
                "INGESTION_SEARCH_UNAVAILABLE",
                "\u6b63\u5f0f\u77e5\u8bc6\u7d22\u5f15\u6682\u65f6\u4e0d\u53ef\u7528");

        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.errorCode())
                .isEqualTo("INGESTION_SEARCH_UNAVAILABLE");
        assertThat(failed.chunksIndexed()).isEqualTo(2);
        assertThat(job.getErrorMessage())
                .isEqualTo("\u6b63\u5f0f\u77e5\u8bc6\u7d22\u5f15\u6682\u65f6\u4e0d\u53ef\u7528");
        verify(jobMapper).update(
                any(KbIngestionJob.class), any());
    }

    @Test
    void failureCasLoserDoesNotOverwriteSucceededWinner() {
        KbIngestionJob running = job(33L, 22L, "RUNNING");
        KbIngestionJob succeededWinner = job(33L, 22L, "SUCCEEDED");
        KbDocumentVersion version = version(22L, 21L, sha256("\u6b63\u6587"));
        KnowledgeDocument document = formalDocument(21L, 22L);
        when(jobMapper.selectById(33L)).thenReturn(running);
        when(jobMapper.selectOne(any())).thenReturn(succeededWinner);
        when(jobMapper.update(any(KbIngestionJob.class), any()))
                .thenReturn(0);
        when(versionMapper.selectById(22L)).thenReturn(version);
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));

        LegacyIngestionJobView result = service.markFailed(
                33L,
                0,
                "INGESTION_SEARCH_UNAVAILABLE",
                "\u6b63\u5f0f\u77e5\u8bc6\u7d22\u5f15\u6682\u65f6\u4e0d\u53ef\u7528");

        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.errorCode()).isNull();
        verify(jobMapper).selectOne(argThat(wrapper ->
                wrapper.getSqlSegment()
                        .toUpperCase(Locale.ROOT)
                        .contains("FOR UPDATE")));
    }

    @Test
    void findByJobKeyProjectsJoinedLegacyIdentityAndReturnsNullWhenAbsent() {
        when(jobMapper.selectOne(any()))
                .thenReturn(job(33L, 22L, "RUNNING"), (KbIngestionJob) null);
        when(versionMapper.selectById(22L))
                .thenReturn(version(22L, 21L, sha256("\u6b63\u6587")));
        when(documentMapper.selectById(21L))
                .thenReturn(formalDocument(21L, null));
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));

        LegacyIngestionJobView found = service.findByJobKey("job-key");

        assertThat(found.jobKey()).isEqualTo("job-key");
        assertThat(found.legacyDocumentId()).isEqualTo(7L);
        assertThat(found.documentId()).isEqualTo(21L);
        assertThat(found.documentVersionId()).isEqualTo(22L);
        assertThat(service.findByJobKey("missing")).isNull();
    }

    @Test
    void casWriteTransactionsUseReadCommittedWinnerReloads()
            throws Exception {
        assertThat(LegacyIngestionPersistenceService.class
                .getMethod(
                        "prepare", long.class, String.class, List.class)
                .getAnnotation(
                        org.springframework.transaction.annotation
                                .Transactional.class)
                .isolation())
                .isEqualTo(Isolation.READ_COMMITTED);
        assertThat(LegacyIngestionPersistenceService.class
                .getMethod("finalizeSuccess", long.class)
                .getAnnotation(
                        org.springframework.transaction.annotation
                                .Transactional.class)
                .isolation())
                .isEqualTo(Isolation.READ_COMMITTED);
        assertThat(LegacyIngestionPersistenceService.class
                .getMethod(
                        "markFailed",
                        long.class,
                        int.class,
                        String.class,
                        String.class)
                .getAnnotation(
                        org.springframework.transaction.annotation
                                .Transactional.class)
                .isolation())
                .isEqualTo(Isolation.READ_COMMITTED);
    }

    @Test
    void chunkDraftRejectsInvalidSequenceContentAndHash() {
        assertThatThrownBy(() -> new LegacyChunkDraft(
                -1, null, null, "\u6b63\u6587", sha256("\u6b63\u6587")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LegacyChunkDraft(
                0, null, null, "  ", sha256("")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LegacyChunkDraft(
                0, null, null, "\u6b63\u6587", "ABC"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assignCreatedIds() {
        doAnswer(invocation -> {
            ((KnowledgeDocument) invocation.getArgument(0)).setId(21L);
            return 1;
        }).when(documentMapper).insert(any(KnowledgeDocument.class));
        doAnswer(invocation -> {
            ((KbLegacyImportLink) invocation.getArgument(0)).setId(23L);
            return 1;
        }).when(linkMapper).insert(any(KbLegacyImportLink.class));
        doAnswer(invocation -> {
            ((KbDocumentVersion) invocation.getArgument(0)).setId(22L);
            return 1;
        }).when(versionMapper).insert(any(KbDocumentVersion.class));
        doAnswer(invocation -> {
            ((KbIngestionJob) invocation.getArgument(0)).setId(33L);
            return 1;
        }).when(jobMapper).insert(any(KbIngestionJob.class));
        AtomicLong chunkIds = new AtomicLong(10L);
        doAnswer(invocation -> {
            ((KbChunkRef) invocation.getArgument(0))
                    .setId(chunkIds.incrementAndGet());
            return 1;
        }).when(chunkMapper).insert(any(KbChunkRef.class));
    }

    private ExistingRows stubExisting(String status) {
        LegalDocument source = eligibleSource(7L, "\u7b2c\u4e00\u6761\u6b63\u6587");
        String hash = sha256(source.getRawText());
        KnowledgeDocument document = formalDocument(21L, 22L);
        KbDocumentVersion version = version(22L, 21L, hash);
        KbIngestionJob job = job(33L, 22L, status);
        when(legalDocumentMapper.selectOne(any())).thenReturn(source);
        when(linkMapper.selectOne(any())).thenReturn(link(7L, 21L));
        when(documentMapper.selectById(21L)).thenReturn(document);
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(jobMapper.selectOne(any())).thenReturn(job);
        when(chunkMapper.selectList(any())).thenReturn(List.of(
                chunk(11L, 22L, 33L, "new-es-1", drafts().get(0)),
                chunk(12L, 22L, 33L, "new-es-2", drafts().get(1))));
        return new ExistingRows(hash, job);
    }

    private LegalDocument eligibleSource(long id, String rawText) {
        LegalDocument source = new LegalDocument();
        source.setId(id);
        source.setGroupCode("G1");
        source.setSourceTitle("\u52b3\u52a8\u6cd5");
        source.setSourceUrl("https://example.test/law");
        source.setDocType("LOCAL_LAW");
        source.setTopicTags("  \u52b3\u52a8\u5173\u7cfb  ");
        source.setEffectiveStatus("EFFECTIVE");
        source.setStatus("PUBLISHED");
        source.setRawText(rawText);
        return source;
    }

    private KnowledgeDocument formalDocument(long id, Long currentVersionId) {
        KnowledgeDocument document = new KnowledgeDocument();
        document.setId(id);
        document.setPublicId("01AAAAAAAAAAAAAAAAAAAAAAAA");
        document.setTitle("\u52b3\u52a8\u6cd5");
        document.setDocumentType("LAW");
        document.setCurrentVersionId(currentVersionId);
        document.setStatus(currentVersionId == null ? "DRAFT" : "PUBLISHED");
        return document;
    }

    private KbDocumentVersion version(
            long id, long documentId, String contentHash) {
        KbDocumentVersion version = new KbDocumentVersion();
        version.setId(id);
        version.setDocumentId(documentId);
        version.setVersionNo("legacy-" + contentHash.substring(0, 12));
        version.setContentSha256(contentHash);
        version.setValidityStatus("PENDING");
        version.setReviewStatus("PENDING");
        return version;
    }

    private KbIngestionJob job(long id, long versionId, String status) {
        KbIngestionJob job = new KbIngestionJob();
        job.setId(id);
        job.setJobKey("job-key");
        job.setDocumentVersionId(versionId);
        job.setStatus(status);
        job.setAttemptNo(1);
        job.setChunksTotal(2);
        job.setChunksIndexed(0);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        job.setStartedAt(LocalDateTime.now().minusMinutes(1));
        return job;
    }

    private KbLegacyImportLink link(long legacyId, long documentId) {
        KbLegacyImportLink link = new KbLegacyImportLink();
        link.setId(23L);
        link.setLegacyDocumentId(legacyId);
        link.setDocumentId(documentId);
        return link;
    }

    private KbChunkRef chunk(
            long id,
            long versionId,
            long jobId,
            String esDocumentId,
            LegacyChunkDraft draft) {
        KbChunkRef chunk = new KbChunkRef();
        chunk.setId(id);
        chunk.setDocumentVersionId(versionId);
        chunk.setIngestionJobId(jobId);
        chunk.setChunkNo(draft.chunkNo());
        chunk.setSectionPath(draft.sectionPath());
        chunk.setArticleNo(draft.articleNo());
        chunk.setContentSha256(draft.contentSha256());
        chunk.setEsDocumentId(esDocumentId);
        chunk.setStatus("ACTIVE");
        return chunk;
    }

    private List<LegacyChunkDraft> drafts() {
        return List.of(
                new LegacyChunkDraft(
                        0,
                        "\u7b2c\u4e00\u7ae0",
                        "\u7b2c\u4e00\u6761",
                        "\u7b2c\u4e00\u6761\u6b63\u6587",
                        sha256("\u7b2c\u4e00\u6761\u6b63\u6587")),
                new LegacyChunkDraft(
                        1,
                        "\u7b2c\u4e00\u7ae0",
                        "\u7b2c\u4e8c\u6761",
                        "\u7b2c\u4e8c\u6761\u6b63\u6587",
                        sha256("\u7b2c\u4e8c\u6761\u6b63\u6587")));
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

    private record ExistingRows(String contentHash, KbIngestionJob job) {
    }

    private static final class RecordingTransactionManager
            extends AbstractPlatformTransactionManager {

        private boolean committed;
        private boolean rolledBack;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(
                Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            committed = true;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rolledBack = true;
        }
    }
}
