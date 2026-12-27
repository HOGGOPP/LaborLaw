package com.laborlaw.ragkbdemo.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.laborlaw.ragkbdemo.controller.GlobalExceptionHandler;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbIngestionJob;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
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
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LegacyKnowledgeIngestionServiceTest {

    private LegalDocumentMapper legalDocumentMapper;
    private EsIndexService esIndexService;
    private EmbeddingGateway embeddingGateway;
    private LegacyIngestionPersistenceService persistenceService;
    private KnowledgeIndexGateway knowledgeIndexGateway;
    private LegacyKnowledgeIngestionService service;

    @BeforeEach
    void setUp() {
        legalDocumentMapper = mock(LegalDocumentMapper.class);
        esIndexService = mock(EsIndexService.class);
        embeddingGateway = mock(EmbeddingGateway.class);
        persistenceService = mock(LegacyIngestionPersistenceService.class);
        knowledgeIndexGateway = mock(KnowledgeIndexGateway.class);
        service = new LegacyKnowledgeIngestionService(
                legalDocumentMapper,
                esIndexService,
                embeddingGateway,
                persistenceService,
                knowledgeIndexGateway);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "EFFECTIVE", "effective", "ACTIVE", "有效", "现行有效"})
    void acceptsApprovedEffectiveStatuses(String status) {
        LegalDocument source = source(status, "第一条 正文");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);
        when(esIndexService.splitLegalDocument(source.getRawText()))
                .thenReturn(List.of(chunk(0, "第一条", "第一条 正文")));
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenReturn(existingPreparation("SUCCEEDED"));

        assertThat(service.importLegacy(7L).status()).isEqualTo("SUCCEEDED");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "DRAFT", "EXPIRED", "REPEALED", "未知",
            "鏈夋晥", "鐜拌鏈夋晥"})
    void rejectsUnapprovedEffectiveStatuses(String status) {
        when(legalDocumentMapper.selectById(7L))
                .thenReturn(source(status, "第一条 正文"));

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @Test
    void rejectsMissingSource() {
        when(legalDocumentMapper.selectById(7L)).thenReturn(null);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(404);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @Test
    void rejectsDisabledSource() {
        LegalDocument source = source("EFFECTIVE", "第一条 正文");
        source.setStatus("disabled");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @Test
    void rejectsBlankTitle() {
        LegalDocument source = source("EFFECTIVE", "第一条 正文");
        source.setSourceTitle(" ");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @Test
    void rejectsBlankContent() {
        LegalDocument source = source("EFFECTIVE", " ");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @Test
    void rejectsContentThatProducesNoChunks() {
        LegalDocument source = source("EFFECTIVE", "无法切分的正文");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);
        when(esIndexService.splitLegalDocument(source.getRawText()))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCEEDED", "RUNNING"})
    void returnsExistingJobsWithoutExternalWork(String status) {
        stubSourceAndChunks();
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenReturn(existingPreparation(status));

        LegacyIngestionJobView result = service.importLegacy(7L);

        assertThat(result.status()).isEqualTo(status);
        verifyNoInteractions(embeddingGateway, knowledgeIndexGateway);
        verify(persistenceService, never()).finalizeSuccess(33L);
    }

    @Test
    void reloadsWinnerAfterPreparationUniqueKeyRace() {
        stubSourceAndChunks();
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenThrow(new DuplicateKeyException("simulated race"));
        when(persistenceService.reloadExisting(eq(7L), anyString()))
                .thenReturn(existingPreparation("RUNNING"));

        assertThat(service.importLegacy(7L).status()).isEqualTo("RUNNING");
        verifyNoInteractions(embeddingGateway, knowledgeIndexGateway);
    }

    @Test
    void embedsStagesActivatesSupersedesThenFinalizes() {
        stubExecutable();
        LegacyIngestionJobView succeeded = jobView("SUCCEEDED", null);
        when(persistenceService.finalizeSuccess(33L)).thenReturn(succeeded);

        assertThat(service.importLegacy(7L)).isSameAs(succeeded);

        InOrder order = inOrder(
                embeddingGateway, knowledgeIndexGateway, persistenceService);
        order.verify(embeddingGateway, times(2)).embed(anyString());
        order.verify(knowledgeIndexGateway).initialize();
        order.verify(knowledgeIndexGateway).stage(anyList());
        order.verify(knowledgeIndexGateway).activate(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        order.verify(knowledgeIndexGateway).supersede(
                List.of("old-es-1", "old-es-2"));
        order.verify(persistenceService).finalizeSuccess(33L);

        ArgumentCaptor<List<KnowledgeIndexDocument>> captor = listCaptor();
        verify(knowledgeIndexGateway).stage(captor.capture());
        assertThat(captor.getValue()).allSatisfy(document -> {
            assertThat(document.documentStatus()).isEqualTo("INGESTING");
            assertThat(document.chunkRefId()).isPositive();
            assertThat(document.documentVersionId()).isPositive();
            assertThat(document.ingestionJobId()).isPositive();
            assertThat(document.jurisdictionCode()).isEqualTo("CN");
            assertThat(document.sourceTitle()).isEqualTo("劳动法");
            assertThat(document.sourceLabel()).isEqualTo("legacy-import");
            assertThat(document.authorityLevel()).isEqualTo(3);
            assertThat(document.effectiveFrom()).isNull();
            assertThat(document.effectiveTo()).isNull();
        });
    }

    @Test
    void usesTrimmedLegacyGroupCodeAsSourceLabel() {
        stubSourceAndChunks();
        LegacyIngestionPreparation preparation = executablePreparation();
        preparation.source().setGroupCode("  labor-law-cn  ");
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenReturn(preparation);
        when(embeddingGateway.embed(anyString()))
                .thenReturn(List.of(0.1, 0.2));
        when(persistenceService.finalizeSuccess(33L))
                .thenReturn(jobView("SUCCEEDED", null));

        service.importLegacy(7L);

        ArgumentCaptor<List<KnowledgeIndexDocument>> captor = listCaptor();
        verify(knowledgeIndexGateway).stage(captor.capture());
        assertThat(captor.getValue()).allSatisfy(document -> {
            assertThat(document.sourceTitle()).isEqualTo("劳动法");
            assertThat(document.sourceLabel()).isEqualTo("labor-law-cn");
        });
    }

    @Test
    void forwardsVersionMetadataAndIndexesEffectiveDates() {
        stubSourceAndChunks();
        LocalKnowledgeManifest.VersionMetadata metadata =
                new LocalKnowledgeManifest.VersionMetadata(
                        "2010-rev",
                        LocalDate.of(2010, 12, 20),
                        LocalDate.of(2011, 1, 1),
                        LocalDate.of(2025, 12, 31));
        LegacyIngestionPreparation preparation = executablePreparation();
        preparation.version().setEffectiveDate(LocalDate.of(2011, 1, 1));
        preparation.version().setExpiryDate(LocalDate.of(2025, 12, 31));
        when(persistenceService.prepare(
                eq(7L), anyString(), anyList(), eq(metadata)))
                .thenReturn(preparation);
        when(embeddingGateway.embed(anyString()))
                .thenReturn(List.of(0.1, 0.2));
        when(persistenceService.finalizeSuccess(33L))
                .thenReturn(jobView("SUCCEEDED", null));

        assertThat(service.importLegacy(7L, metadata).status())
                .isEqualTo("SUCCEEDED");

        verify(persistenceService).prepare(
                eq(7L), anyString(), anyList(), eq(metadata));
        ArgumentCaptor<List<KnowledgeIndexDocument>> captor = listCaptor();
        verify(knowledgeIndexGateway).stage(captor.capture());
        assertThat(captor.getValue()).allSatisfy(document -> {
            assertThat(document.effectiveFrom())
                    .isEqualTo(LocalDate.of(2011, 1, 1));
            assertThat(document.effectiveTo())
                    .isEqualTo(LocalDate.of(2025, 12, 31));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "SEARCH_CONFIGURATION_ERROR",
            "EMBEDDING_DIMENSION_MISMATCH"})
    void mapsEmbeddingConfigurationFailuresSafely(String diagnosticCode) {
        stubExecutable();
        when(embeddingGateway.embed(anyString())).thenThrow(
                new RagRetrievalException(
                        diagnosticCode,
                        "secret-api-key",
                        new IllegalStateException("provider-body-marker")));
        when(persistenceService.markFailed(
                eq(33L), eq(0), anyString(), anyString()))
                .thenAnswer(invocation -> jobView(
                        "FAILED", invocation.getArgument(2)));

        assertSafeFailure(
                "INGESTION_CONFIGURATION_ERROR",
                "secret-api-key",
                "provider-body-marker",
                "第一条 正文");
    }

    @Test
    void embeddingFailureCompensatesAndRecordsSafeFailure() {
        stubExecutable();
        when(embeddingGateway.embed(anyString())).thenThrow(
                new RagRetrievalException(
                        "EMBEDDING_UNAVAILABLE",
                        "provider-body-marker",
                        new IllegalStateException("secret-api-key")));
        LegacyIngestionJobView failed =
                jobView("FAILED", "INGESTION_EMBEDDING_UNAVAILABLE");
        when(persistenceService.markFailed(
                eq(33L), eq(0),
                eq("INGESTION_EMBEDDING_UNAVAILABLE"), anyString()))
                .thenReturn(failed);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOfSatisfying(
                        LegacyKnowledgeIngestionException.class, ex -> {
                            assertThat(ex.getStatusCode()).isEqualTo(503);
                            assertThat(ex.getDiagnosticCode()).isEqualTo(
                                    "INGESTION_EMBEDDING_UNAVAILABLE");
                            assertThat(ex.getJob()).isSameAs(failed);
                            assertThat(ex.getCause()).isNull();
                            assertThat(stackTrace(ex)).doesNotContain(
                                    "第一条 正文", "[0.1, 0.2]",
                                    "secret-api-key", "provider-body-marker");
                        });
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
    }

    @Test
    void stageFailureDeletesNewDocumentsAndReactivatesOldVersion() {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                "INDEX_UNAVAILABLE", "provider-body-marker"))
                .when(knowledgeIndexGateway).stage(anyList());
        LegacyIngestionJobView failed =
                jobView("FAILED", "INGESTION_SEARCH_UNAVAILABLE");
        when(persistenceService.markFailed(
                eq(33L), eq(0),
                eq("INGESTION_SEARCH_UNAVAILABLE"), anyString()))
                .thenReturn(failed);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOfSatisfying(
                        LegacyKnowledgeIngestionException.class, ex -> {
                            assertThat(ex.getDiagnosticCode()).isEqualTo(
                                    "INGESTION_SEARCH_UNAVAILABLE");
                            assertThat(ex.getJob()).isSameAs(failed);
                        });
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
    }

    @ParameterizedTest
    @CsvSource({
            "INDEX_CONFIGURATION_ERROR, INGESTION_CONFIGURATION_ERROR",
            "INDEX_UNAVAILABLE, INGESTION_SEARCH_UNAVAILABLE",
            "INDEX_PROTOCOL_ERROR, INGESTION_SEARCH_PROTOCOL_ERROR"
    })
    void mapsKnowledgeIndexGatewayDiagnostics(
            String gatewayCode,
            String ingestionCode
    ) {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                gatewayCode, "provider-body-marker"))
                .when(knowledgeIndexGateway).stage(anyList());
        stubFailureView(ingestionCode);

        assertSafeFailure(ingestionCode, "provider-body-marker");
    }

    @Test
    void activationFailureIsMappedToSearchProtocolFailure() {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                "INDEX_PROTOCOL_ERROR", "provider-body-marker"))
                .when(knowledgeIndexGateway)
                .activate(List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        stubFailureView("INGESTION_SEARCH_PROTOCOL_ERROR");

        assertSafeFailure(
                "INGESTION_SEARCH_PROTOCOL_ERROR", "provider-body-marker");
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
    }

    @Test
    void supersessionFailureRestoresOldPublishedVersion() {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                "INDEX_UNAVAILABLE", "provider-body-marker"))
                .when(knowledgeIndexGateway).supersede(
                        List.of("old-es-1", "old-es-2"));
        stubFailureView("INGESTION_SEARCH_UNAVAILABLE");

        assertSafeFailure(
                "INGESTION_SEARCH_UNAVAILABLE", "provider-body-marker");
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway, times(2)).activate(anyList());
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
    }

    @Test
    void compensationFailureUsesFixedSafeDiagnostic() {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                "INDEX_UNAVAILABLE", "provider-body-marker"))
                .when(knowledgeIndexGateway).stage(anyList());
        doThrow(new IllegalStateException("secret-api-key"))
                .when(knowledgeIndexGateway).delete(anyList());
        doThrow(new IllegalStateException("old-index-secret"))
                .when(knowledgeIndexGateway).activate(
                        List.of("old-es-1", "old-es-2"));
        LegacyIngestionJobView failed =
                jobView("FAILED", "INGESTION_COMPENSATION_INCOMPLETE");
        when(persistenceService.markFailed(
                eq(33L), eq(0),
                eq("INGESTION_COMPENSATION_INCOMPLETE"), anyString()))
                .thenReturn(failed);

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOfSatisfying(
                        LegacyKnowledgeIngestionException.class, ex -> {
                            assertThat(ex.getDiagnosticCode()).isEqualTo(
                                    "INGESTION_COMPENSATION_INCOMPLETE");
                            assertThat(ex.getJob()).isSameAs(failed);
                            assertThat(ex.getCause()).isNull();
                            assertThat(stackTrace(ex)).doesNotContain(
                                    "第一条 正文", "[0.1, 0.2]",
                                    "secret-api-key", "provider-body-marker",
                                    "old-index-secret");
                        });
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
    }

    @Test
    void failureRecordingFailureIsSanitizedBeforeGlobalAdvice() {
        stubExecutable();
        doThrow(new KnowledgeIndexException(
                "INDEX_UNAVAILABLE", "provider-body-marker"))
                .when(knowledgeIndexGateway).stage(anyList());
        when(persistenceService.markFailed(
                eq(33L), eq(0),
                eq("INGESTION_SEARCH_UNAVAILABLE"), anyString()))
                .thenThrow(new DataAccessResourceFailureException(
                        "database-password-provider-body-marker"));

        Throwable failure = catchThrowable(() -> service.importLegacy(7L));

        assertSafeGlobalAdvice(
                failure,
                "database-password-provider-body-marker",
                "provider-body-marker");
        assertThat(failure)
                .isInstanceOfSatisfying(
                        LegacyKnowledgeIngestionException.class, ex -> {
                            assertThat(ex.getStatusCode()).isEqualTo(500);
                            assertThat(ex.getMessage()).isEqualTo(
                                    "Ingestion persistence operation failed");
                            assertThat(ex.getCause()).isNull();
                            assertThat(ex.getJob()).isNull();
                        });
    }

    @Test
    void failedRetryReusesDeterministicIdsAndCanSucceed() {
        stubSourceAndChunks();
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenReturn(executablePreparation());
        when(embeddingGateway.embed(anyString()))
                .thenReturn(List.of(0.1, 0.2));
        doThrow(new KnowledgeIndexException(
                "INDEX_UNAVAILABLE", "first failure"))
                .doNothing()
                .when(knowledgeIndexGateway).stage(anyList());
        stubFailureView("INGESTION_SEARCH_UNAVAILABLE");
        when(persistenceService.finalizeSuccess(33L))
                .thenReturn(jobView("SUCCEEDED", null));

        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOf(LegacyKnowledgeIngestionException.class);
        assertThat(service.importLegacy(7L).status()).isEqualTo("SUCCEEDED");

        ArgumentCaptor<List<KnowledgeIndexDocument>> captor = listCaptor();
        verify(knowledgeIndexGateway, times(2)).stage(captor.capture());
        assertThat(documentIds(captor.getAllValues().get(0)))
                .containsExactlyElementsOf(
                        documentIds(captor.getAllValues().get(1)));
    }

    @Test
    void finalizationCompensationFailureRecordsIncompleteDiagnostic() {
        stubExecutable();
        when(persistenceService.finalizeSuccess(33L))
                .thenThrow(new IllegalStateException(
                        "database-password-provider-body-marker"));
        doThrow(new IllegalStateException("delete failure"))
                .when(knowledgeIndexGateway).delete(
                        List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        LegacyIngestionJobView failed =
                jobView("FAILED", "INGESTION_COMPENSATION_INCOMPLETE");
        when(persistenceService.markFailed(
                eq(33L), eq(0),
                eq("INGESTION_COMPENSATION_INCOMPLETE"), eq("Ingestion compensation could not be completed")))
                .thenReturn(failed);

        Throwable failure = catchThrowable(() -> service.importLegacy(7L));

        assertSafeGlobalAdvice(
                failure, "database-password-provider-body-marker");
        assertThat(failure).isInstanceOfSatisfying(
                LegacyKnowledgeIngestionException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(500);
                    assertThat(ex.getDiagnosticCode()).isEqualTo(
                            "INGESTION_COMPENSATION_INCOMPLETE");
                    assertThat(ex.getJob()).isSameAs(failed);
                    assertThat(ex.getCause()).isNull();
                });
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
        verify(persistenceService).markFailed(
                eq(33L), eq(0),
                eq("INGESTION_COMPENSATION_INCOMPLETE"),
                eq("Ingestion compensation could not be completed"));
    }

    @Test
    void finalizationFailureMarksFailedAfterSuccessfulCompensation() {
        stubExecutable();
        when(persistenceService.finalizeSuccess(33L))
                .thenThrow(new DataAccessResourceFailureException(
                        "database-password-provider-body-marker"));
        LegacyIngestionJobView failed = jobView("FAILED", null);
        when(persistenceService.markFailed(
                eq(33L), eq(0), isNull(),
                eq("Ingestion persistence operation failed")))
                .thenReturn(failed);

        Throwable failure = catchThrowable(() -> service.importLegacy(7L));

        assertSafeGlobalAdvice(
                failure, "database-password-provider-body-marker");
        assertThat(failure).isInstanceOfSatisfying(
                LegacyKnowledgeIngestionException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(500);
                    assertThat(ex.getDiagnosticCode()).isNull();
                    assertThat(ex.getJob()).isSameAs(failed);
                    assertThat(ex.getCause()).isNull();
                });
        verify(knowledgeIndexGateway).delete(
                List.of("kb-v22-c0-a", "kb-v22-c1-b"));
        verify(knowledgeIndexGateway).activate(
                List.of("old-es-1", "old-es-2"));
        verify(persistenceService).markFailed(
                eq(33L), eq(0), isNull(),
                eq("Ingestion persistence operation failed"));
    }

    @Test
    void finalizationFailureRecordingFailureIsSanitized() {
        stubExecutable();
        when(persistenceService.finalizeSuccess(33L))
                .thenThrow(new DataAccessResourceFailureException(
                        "database-password-provider-body-marker"));
        when(persistenceService.markFailed(
                eq(33L), eq(0), isNull(),
                eq("Ingestion persistence operation failed")))
                .thenThrow(new IllegalStateException(
                        "mark-failed-secret-marker"));

        Throwable failure = catchThrowable(() -> service.importLegacy(7L));

        assertSafeGlobalAdvice(
                failure,
                "database-password-provider-body-marker",
                "mark-failed-secret-marker");
        assertThat(failure).isInstanceOfSatisfying(
                LegacyKnowledgeIngestionException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(500);
                    assertThat(ex.getDiagnosticCode()).isNull();
                    assertThat(ex.getMessage()).isEqualTo(
                            "Ingestion persistence operation failed");
                    assertThat(ex.getJob()).isNull();
                    assertThat(ex.getCause()).isNull();
                });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "01AAAAAAAAAAAAAAAAAAAAAAA",
            "01AAAAAAAAAAAAAAAAAAAAAAAAA",
            "01AAAAAAAAAAAAAAAAAAAAAAAI",
            "01aaaaaaaaaaaaaaaaaaaaaaaa",
            "01AAAAAAAAAAAAAAAAAAAAAAA-"})
    void rejectsInvalidJobKeys(String jobKey) {
        assertThatThrownBy(() -> service.getStatus(jobKey))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(400);
        verifyNoInteractions(persistenceService);
    }

    @Test
    void returnsExistingStatus() {
        String jobKey = "01AAAAAAAAAAAAAAAAAAAAAAAA";
        LegacyIngestionJobView view = jobView("RUNNING", null);
        when(persistenceService.findByJobKey(jobKey)).thenReturn(view);

        assertThat(service.getStatus(jobKey)).isSameAs(view);
    }

    @Test
    void rejectsMissingStatus() {
        String jobKey = "01AAAAAAAAAAAAAAAAAAAAAAAA";
        when(persistenceService.findByJobKey(jobKey)).thenReturn(null);

        assertThatThrownBy(() -> service.getStatus(jobKey))
                .isInstanceOf(ApiOperationException.class)
                .extracting("statusCode")
                .isEqualTo(404);
    }

    private void assertSafeGlobalAdvice(
            Throwable failure, String... forbiddenMarkers) {
        Logger logger = (Logger) LoggerFactory.getLogger(
                GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<?> response = handleThroughGlobalAdvice(failure);
            assertThat(response.getStatusCode().value()).isEqualTo(500);
            assertThat(response.getBody()).isInstanceOf(ApiResponse.class);
            ApiResponse<?> body = (ApiResponse<?>) response.getBody();
            String responseText = body.getCode() + "\n"
                    + body.getMessage() + "\n" + body.getData();
            String logs = appender.list.stream()
                    .map(event -> event.getFormattedMessage() + "\n"
                            + (event.getThrowableProxy() == null
                            ? "" : ThrowableProxyUtil.asString(
                                    event.getThrowableProxy())))
                    .reduce("", (left, right) -> left + "\n" + right);
            assertThat(responseText).doesNotContain(forbiddenMarkers);
            assertThat(logs).doesNotContain(forbiddenMarkers);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private ResponseEntity<?> handleThroughGlobalAdvice(Throwable failure) {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        if (failure instanceof LegacyKnowledgeIngestionException ingestion) {
            return handler.handleLegacyIngestion(ingestion);
        }
        if (failure instanceof DataAccessException dataAccess) {
            return handler.handleDataAccess(dataAccess);
        }
        if (failure instanceof Exception exception) {
            return handler.handleUnexpected(exception);
        }
        throw new AssertionError("Unexpected throwable type", failure);
    }

    private void assertSafeFailure(
            String expectedCode, String... forbiddenMarkers) {
        assertThatThrownBy(() -> service.importLegacy(7L))
                .isInstanceOfSatisfying(
                        LegacyKnowledgeIngestionException.class, ex -> {
                            assertThat(ex.getStatusCode()).isEqualTo(503);
                            assertThat(ex.getDiagnosticCode())
                                    .isEqualTo(expectedCode);
                            assertThat(ex.getCause()).isNull();
                            assertThat(stackTrace(ex))
                                    .doesNotContain(forbiddenMarkers);
                        });
    }

    private void stubFailureView(String expectedCode) {
        when(persistenceService.markFailed(
                eq(33L), eq(0), eq(expectedCode), anyString()))
                .thenReturn(jobView("FAILED", expectedCode));
    }
    private void stubExecutable() {
        stubSourceAndChunks();
        when(persistenceService.prepare(eq(7L), anyString(), anyList()))
                .thenReturn(executablePreparation());
        when(embeddingGateway.embed(anyString()))
                .thenReturn(List.of(0.1, 0.2));
    }

    private void stubSourceAndChunks() {
        LegalDocument source = source("EFFECTIVE", "第一条 正文\n第二条 正文");
        when(legalDocumentMapper.selectById(7L)).thenReturn(source);
        when(esIndexService.splitLegalDocument(source.getRawText()))
                .thenReturn(List.of(
                        chunk(0, "第一条", "第一条 正文"),
                        chunk(1, "第二条", "第二条 正文")));
    }

    private LegacyIngestionPreparation executablePreparation() {
        return preparation(LegacyIngestionDisposition.EXECUTE, "RUNNING");
    }

    private LegacyIngestionPreparation existingPreparation(String status) {
        return preparation(LegacyIngestionDisposition.RETURN_EXISTING, status);
    }

    private LegacyIngestionPreparation preparation(
            LegacyIngestionDisposition disposition, String status) {
        LegalDocument source = source("EFFECTIVE", "第一条 正文\n第二条 正文");
        KnowledgeDocument document = new KnowledgeDocument();
        document.setId(21L);
        document.setTitle("劳动法");
        document.setJurisdictionCode("CN");
        document.setAuthorityLevel(3);
        KbDocumentVersion version = new KbDocumentVersion();
        version.setId(22L);
        version.setDocumentId(21L);
        KbIngestionJob job = new KbIngestionJob();
        job.setId(33L);
        job.setJobKey("01AAAAAAAAAAAAAAAAAAAAAAAA");
        job.setDocumentVersionId(22L);
        job.setStatus(status);
        job.setAttemptNo(1);
        job.setChunksTotal(2);
        job.setChunksIndexed(0);
        job.setCreatedAt(LocalDateTime.now().minusMinutes(2));
        job.setStartedAt(LocalDateTime.now().minusMinutes(1));
        List<LegacyChunkDraft> drafts = List.of(
                draft(0, "第一条", "第一条 正文"),
                draft(1, "第二条", "第二条 正文"));
        return new LegacyIngestionPreparation(
                disposition,
                source,
                document,
                version,
                job,
                List.of(
                        new PreparedChunkRef(
                                41L, 22L, 33L, "kb-v22-c0-a",
                                drafts.get(0)),
                        new PreparedChunkRef(
                                42L, 22L, 33L, "kb-v22-c1-b",
                                drafts.get(1))),
                List.of("old-es-1", "old-es-2"));
    }

    private LegacyIngestionJobView jobView(String status, String errorCode) {
        return new LegacyIngestionJobView(
                "01AAAAAAAAAAAAAAAAAAAAAAAA",
                7L, 21L, 22L, status, 1, 2,
                "SUCCEEDED".equals(status) ? 2 : 0,
                errorCode,
                LocalDateTime.now().minusMinutes(2),
                LocalDateTime.now().minusMinutes(1),
                "RUNNING".equals(status) ? null : LocalDateTime.now());
    }

    private LegalDocument source(String effectiveStatus, String rawText) {
        LegalDocument source = new LegalDocument();
        source.setId(7L);
        source.setSourceTitle("劳动法");
        source.setSourceUrl("https://example.test/law");
        source.setDocType("LOCAL_LAW");
        source.setEffectiveStatus(effectiveStatus);
        source.setStatus("PUBLISHED");
        source.setRawText(rawText);
        return source;
    }

    private EsIndexService.LegalKnowledgeChunk chunk(
            int index, String articleNo, String content) {
        return new EsIndexService.LegalKnowledgeChunk(
                index, articleNo, "第一章", List.of(), content);
    }

    private LegacyChunkDraft draft(
            int index, String articleNo, String content) {
        return new LegacyChunkDraft(
                index, "第一章", articleNo, content, sha256(content));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private ArgumentCaptor<List<KnowledgeIndexDocument>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private List<String> documentIds(
            List<KnowledgeIndexDocument> documents) {
        return documents.stream()
                .map(KnowledgeIndexDocument::esDocumentId)
                .toList();
    }

    private String stackTrace(Throwable throwable) {
        StringWriter buffer = new StringWriter();
        throwable.printStackTrace(new PrintWriter(buffer));
        return buffer.toString();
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
