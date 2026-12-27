package com.laborlaw.ragkbdemo.local;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyKnowledgeIngestionException;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.service.LegacyKnowledgeIngestionService;
import com.laborlaw.ragkbdemo.vo.LocalKnowledgeImportVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalKnowledgeDatasetServiceTest {

    @TempDir
    Path dataRoot;

    @Test
    void rejectsManifestPathEscape() {
        LocalKnowledgeManifest.Entry entry = entry(
                "escape", "../secret.json");
        LocalKnowledgeDatasetService service = service(
                List.of(entry), mock(LegalDocumentMapper.class),
                mock(LegacyKnowledgeIngestionService.class));

        assertThatThrownBy(() -> service.resolveDataset(dataRoot, entry))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Local dataset path is invalid");
    }

    @Test
    void rejectsMissingAndNonRegularDatasets() throws IOException {
        LocalKnowledgeDatasetService service = service(
                List.of(), mock(LegalDocumentMapper.class),
                mock(LegacyKnowledgeIngestionService.class));
        LocalKnowledgeManifest.Entry missing =
                entry("missing", "missing.json");
        LocalKnowledgeManifest.Entry directory =
                entry("directory", "directory.json");
        Files.createDirectory(dataRoot.resolve("directory.json"));

        assertThatThrownBy(() -> service.resolveDataset(
                dataRoot, missing))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Local dataset path is invalid");
        assertThatThrownBy(() -> service.resolveDataset(
                dataRoot, directory))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Local dataset path is invalid");
    }

    @Test
    void rejectsMissingAndNonDirectoryRoots() throws IOException {
        LocalKnowledgeDatasetService service = service(
                List.of(), mock(LegalDocumentMapper.class),
                mock(LegacyKnowledgeIngestionService.class));
        LocalKnowledgeManifest.Entry entry =
                entry("dataset", "dataset.json");
        Path missingRoot = dataRoot.resolve("missing-root");
        Path fileRoot = dataRoot.resolve("file-root");
        Files.writeString(fileRoot, "not a directory");

        assertThatThrownBy(() -> service.resolveDataset(
                missingRoot, entry))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Local dataset directory is invalid");
        assertThatThrownBy(() -> service.resolveDataset(
                fileRoot, entry))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Local dataset directory is invalid");
    }

    @Test
    void rejectsArticlesMissingIdTitleOrBody() throws IOException {
        List<String> invalidArticles = List.of(
                "[{\"title\":\"第一条\",\"full_text\":\"正文\"}]",
                "[{\"id\":\"第1条\",\"full_text\":\"正文\"}]",
                "[{\"id\":\"第1条\",\"title\":\"第一条\"}]");

        for (int index = 0; index < invalidArticles.size(); index++) {
            String file = "invalid-" + index + ".json";
            String key = "invalid-" + index;
            Files.writeString(
                    dataRoot.resolve(file),
                    invalidArticles.get(index),
                    StandardCharsets.UTF_8);
            LegacyKnowledgeIngestionService ingestion =
                    mock(LegacyKnowledgeIngestionService.class);
            LocalKnowledgeDatasetService service = service(
                    List.of(entry(key, file)),
                    mock(LegalDocumentMapper.class),
                    ingestion);

            List<LocalKnowledgeImportVO> results =
                    service.importAll(dataRoot);

            assertThat(results).singleElement().satisfies(result -> {
                assertThat(result.key()).isEqualTo(key);
                assertThat(result.status()).isEqualTo("FAILED");
                assertThat(result.jobKey()).isNull();
            });
            verify(ingestion, never()).importLegacy(any(Long.class));
        }
    }

    @Test
    void importsAllEntriesInManifestOrder() throws IOException {
        List<LocalKnowledgeManifest.Entry> entries = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            String key = "dataset-" + index;
            String file = key + ".json";
            writeArticle(file, "第" + index + "条 正文");
            entries.add(entry(key, file));
        }
        LegalDocumentMapper mapper = mock(LegalDocumentMapper.class);
        LegacyKnowledgeIngestionService ingestion =
                mock(LegacyKnowledgeIngestionService.class);
        AtomicLong ids = new AtomicLong(100);
        doAnswer(invocation -> {
            LegalDocument source = invocation.getArgument(0);
            source.setId(ids.incrementAndGet());
            return 1;
        }).when(mapper).insert(any(LegalDocument.class));
        when(ingestion.importLegacy(any(Long.class)))
                .thenAnswer(invocation -> successfulView(
                        invocation.getArgument(0)));

        List<LocalKnowledgeImportVO> results =
                service(entries, mapper, ingestion).importAll(dataRoot);

        assertThat(results)
                .extracting(LocalKnowledgeImportVO::key)
                .containsExactlyElementsOf(
                        entries.stream()
                                .map(LocalKnowledgeManifest.Entry::key)
                                .toList());
        InOrder ordered = inOrder(ingestion);
        for (long id = 101; id <= 108; id++) {
            ordered.verify(ingestion).importLegacy(id);
        }
    }

    @Test
    void unchangedContentReusesTheSameLegacyRow() throws IOException {
        writeArticle("same.json", "第一条 相同正文");
        AtomicReference<LegalDocument> stored = new AtomicReference<>();
        LegalDocumentMapper mapper = statefulMapper(stored, 42L);
        LegacyKnowledgeIngestionService ingestion =
                successfulIngestion();
        LocalKnowledgeDatasetService service = service(
                List.of(entry("same", "same.json")), mapper, ingestion);

        service.importAll(dataRoot);
        service.importAll(dataRoot);

        verify(mapper, times(1)).insert(any(LegalDocument.class));
        verify(mapper, times(1)).updateById(any(LegalDocument.class));
        verify(ingestion, times(2)).importLegacy(42L);
        assertThat(stored.get().getGroupCode()).isEqualTo("local-json:same");
        assertThat(stored.get().getSourceUrl()).isNull();
    }

    @Test
    void changedContentUpdatesTheLegacyRowWithoutChangingItsId()
            throws IOException {
        writeArticle("changing.json", "第一条 初始正文");
        AtomicReference<LegalDocument> stored = new AtomicReference<>();
        LegalDocumentMapper mapper = statefulMapper(stored, 77L);
        LegacyKnowledgeIngestionService ingestion =
                successfulIngestion();
        LocalKnowledgeDatasetService service = service(
                List.of(entry("changing", "changing.json")),
                mapper,
                ingestion);

        service.importAll(dataRoot);
        writeArticle("changing.json", "第一条 修改后的正文");
        service.importAll(dataRoot);

        assertThat(stored.get().getId()).isEqualTo(77L);
        assertThat(stored.get().getRawText())
                .isEqualTo("第一条 修改后的正文");
        verify(mapper).updateById(stored.get());
        verify(ingestion, times(2)).importLegacy(77L);
    }

    @Test
    void duplicateInsertRaceReselectsAndUpdatesWinningRow()
            throws IOException {
        writeArticle("race.json", "第一条 并发正文");
        LegalDocument winner = new LegalDocument();
        winner.setId(88L);
        winner.setGroupCode("local-json:race");
        LegalDocumentMapper mapper = mock(LegalDocumentMapper.class);
        when(mapper.selectOne(any())).thenReturn(null, winner);
        doAnswer(invocation -> {
            throw new DuplicateKeyException(
                    "uk_legal_document_local_json_group");
        }).when(mapper).insert(any(LegalDocument.class));
        LegacyKnowledgeIngestionService ingestion =
                successfulIngestion();

        List<LocalKnowledgeImportVO> results = service(
                List.of(entry("race", "race.json")),
                mapper,
                ingestion).importAll(dataRoot);

        assertThat(results).singleElement().satisfies(result -> {
            assertThat(result.status()).isEqualTo("SUCCEEDED");
            assertThat(result.jobKey())
                    .isEqualTo("01JZZZZZZZZZZZZZZZZZZZZZZZ");
        });
        verify(mapper, times(2)).selectOne(any());
        verify(mapper).updateById(winner);
        verify(ingestion).importLegacy(88L);
        assertThat(winner.getRawText()).isEqualTo("第一条 并发正文");
        assertThat(winner.getSourceUrl()).isNull();
    }

    @Test
    void joinsArticlesDeterministicallyAndPrefersFullText()
            throws IOException {
        Files.writeString(
                dataRoot.resolve("joined.json"),
                """
                        [
                          {"id":"1","title":"一","content":"内容一","full_text":"  全文一  "},
                          {"id":"2","title":"二","content":"  内容二  ","full_text":" "}
                        ]
                        """,
                StandardCharsets.UTF_8);
        LegalDocumentMapper mapper = mock(LegalDocumentMapper.class);
        doAnswer(invocation -> {
            ((LegalDocument) invocation.getArgument(0)).setId(9L);
            return 1;
        }).when(mapper).insert(any(LegalDocument.class));

        service(
                List.of(entry("joined", "joined.json")),
                mapper,
                successfulIngestion()).importAll(dataRoot);

        ArgumentCaptor<LegalDocument> source =
                ArgumentCaptor.forClass(LegalDocument.class);
        verify(mapper).insert(source.capture());
        assertThat(source.getValue().getRawText())
                .isEqualTo("全文一\n\n内容二");
    }

    @Test
    void ingestionFailureReturnsSafeFailedResultAndContinues()
            throws IOException {
        writeArticle("first.json", "第一条 正文");
        writeArticle("second.json", "第二条 正文");
        LegalDocumentMapper mapper = mock(LegalDocumentMapper.class);
        AtomicLong ids = new AtomicLong(5);
        doAnswer(invocation -> {
            ((LegalDocument) invocation.getArgument(0))
                    .setId(ids.incrementAndGet());
            return 1;
        }).when(mapper).insert(any(LegalDocument.class));
        LegacyKnowledgeIngestionService ingestion =
                mock(LegacyKnowledgeIngestionService.class);
        when(ingestion.importLegacy(6L)).thenThrow(
                new LegacyKnowledgeIngestionException(
                        503,
                        "SECRET_PROVIDER_DETAIL",
                        "provider credential leaked",
                        failedView(6L)));
        when(ingestion.importLegacy(7L)).thenReturn(successfulView(7L));

        List<LocalKnowledgeImportVO> results = service(
                List.of(
                        entry("first", "first.json"),
                        entry("second", "second.json")),
                mapper,
                ingestion).importAll(dataRoot);

        assertThat(results).hasSize(2);
        assertThat(results.get(0))
                .isEqualTo(new LocalKnowledgeImportVO(
                        "first",
                        "first.json",
                        "FAILED",
                        "01JZZZZZZZZZZZZZZZZZZZZZZZ",
                        11L,
                        22L,
                        3,
                        0));
        assertThat(results.get(0).toString())
                .doesNotContain("SECRET_PROVIDER_DETAIL")
                .doesNotContain("provider credential leaked");
        assertThat(results.get(1).status()).isEqualTo("SUCCEEDED");
        verify(ingestion).importLegacy(7L);
    }

    @Test
    void forwardsVersionMetadataToIngestionWhenPresent() throws IOException {
        writeArticle("meta.json", "第一条 正文");
        LocalKnowledgeManifest.Entry withMeta = new LocalKnowledgeManifest.Entry(
                "work-injury-insurance",
                "meta.json",
                "工伤保险条例",
                "REGULATION",
                "工伤保险",
                "EFFECTIVE",
                "2010-rev",
                LocalDate.of(2010, 12, 20),
                LocalDate.of(2011, 1, 1),
                null);
        LegalDocumentMapper mapper = statefulMapper(new AtomicReference<>(), 99L);
        LegacyKnowledgeIngestionService ingestion = mock(LegacyKnowledgeIngestionService.class);
        when(ingestion.importLegacy(99L, withMeta.versionMetadata()))
                .thenReturn(successfulView(99L));

        List<LocalKnowledgeImportVO> results =
                service(List.of(withMeta), mapper, ingestion).importAll(dataRoot);

        assertThat(results).singleElement()
                .extracting(LocalKnowledgeImportVO::status)
                .isEqualTo("SUCCEEDED");
        verify(ingestion).importLegacy(99L, withMeta.versionMetadata());
        verify(ingestion, never()).importLegacy(99L);
    }

    private LocalKnowledgeDatasetService service(
            List<LocalKnowledgeManifest.Entry> entries,
            LegalDocumentMapper mapper,
            LegacyKnowledgeIngestionService ingestion) {
        return new LocalKnowledgeDatasetService(
                new LocalKnowledgeManifest(entries),
                new ObjectMapper(),
                mapper,
                ingestion);
    }

    private LegalDocumentMapper statefulMapper(
            AtomicReference<LegalDocument> stored, long id) {
        LegalDocumentMapper mapper = mock(LegalDocumentMapper.class);
        when(mapper.selectOne(any())).thenAnswer(
                invocation -> stored.get());
        doAnswer(invocation -> {
            LegalDocument source = invocation.getArgument(0);
            source.setId(id);
            stored.set(source);
            return 1;
        }).when(mapper).insert(any(LegalDocument.class));
        doAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return 1;
        }).when(mapper).updateById(any(LegalDocument.class));
        return mapper;
    }

    private LegacyKnowledgeIngestionService successfulIngestion() {
        LegacyKnowledgeIngestionService ingestion =
                mock(LegacyKnowledgeIngestionService.class);
        when(ingestion.importLegacy(any(Long.class)))
                .thenAnswer(invocation -> successfulView(
                        invocation.getArgument(0)));
        return ingestion;
    }

    private LocalKnowledgeManifest.Entry entry(
            String key, String file) {
        return new LocalKnowledgeManifest.Entry(
                key,
                file,
                "测试法律",
                "LAW",
                "劳动关系",
                "EFFECTIVE");
    }

    private void writeArticle(String file, String fullText)
            throws IOException {
        Files.writeString(
                dataRoot.resolve(file),
                """
                        [{"id":"第1条","title":"第一条","content":"正文","full_text":"%s"}]
                        """.formatted(fullText),
                StandardCharsets.UTF_8);
    }

    private LegacyIngestionJobView successfulView(long legacyId) {
        return new LegacyIngestionJobView(
                "01JZZZZZZZZZZZZZZZZZZZZZZZ",
                legacyId,
                11L,
                22L,
                "SUCCEEDED",
                1,
                3,
                3,
                null,
                LocalDateTime.of(2026, 7, 26, 10, 0),
                LocalDateTime.of(2026, 7, 26, 10, 1),
                LocalDateTime.of(2026, 7, 26, 10, 2));
    }

    private LegacyIngestionJobView failedView(long legacyId) {
        return new LegacyIngestionJobView(
                "01JZZZZZZZZZZZZZZZZZZZZZZZ",
                legacyId,
                11L,
                22L,
                "FAILED",
                1,
                3,
                0,
                "SECRET_PROVIDER_DETAIL",
                LocalDateTime.of(2026, 7, 26, 10, 0),
                LocalDateTime.of(2026, 7, 26, 10, 1),
                LocalDateTime.of(2026, 7, 26, 10, 2));
    }
}
