package com.laborlaw.ragkbdemo.local;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyKnowledgeIngestionException;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.service.LegacyKnowledgeIngestionService;
import com.laborlaw.ragkbdemo.vo.LocalKnowledgeImportVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public class LocalKnowledgeDatasetService {

    private static final Logger LOGGER = LoggerFactory.getLogger(
            LocalKnowledgeDatasetService.class);

    private final LocalKnowledgeManifest manifest;
    private final ObjectMapper objectMapper;
    private final LegalDocumentMapper legalDocumentMapper;
    private final LegacyKnowledgeIngestionService ingestionService;

    public LocalKnowledgeDatasetService(
            LocalKnowledgeManifest manifest,
            ObjectMapper objectMapper,
            LegalDocumentMapper legalDocumentMapper,
            LegacyKnowledgeIngestionService ingestionService
    ) {
        this.manifest = manifest;
        this.objectMapper = objectMapper;
        this.legalDocumentMapper = legalDocumentMapper;
        this.ingestionService = ingestionService;
    }

    public List<LocalKnowledgeImportVO> importAll(Path dataRoot) {
        Path resolvedRoot = resolveDataRoot(dataRoot);
        List<LocalKnowledgeImportVO> results = new ArrayList<>();
        for (LocalKnowledgeManifest.Entry entry : manifest.entries()) {
            results.add(importDataset(resolvedRoot, entry));
        }
        return List.copyOf(results);
    }

    public Path resolveDataset(
            Path dataRoot,
            LocalKnowledgeManifest.Entry entry
    ) {
        Path resolvedRoot = resolveDataRoot(dataRoot);
        if (entry == null || !StringUtils.hasText(entry.file())) {
            throw invalidDatasetPath();
        }

        Path candidate = resolvedRoot.resolve(entry.file()).normalize();
        if (!candidate.startsWith(resolvedRoot)) {
            throw invalidDatasetPath();
        }
        try {
            Path resolvedDataset = candidate.toRealPath();
            if (!resolvedDataset.startsWith(resolvedRoot)
                    || !Files.isRegularFile(resolvedDataset)) {
                throw invalidDatasetPath();
            }
            return resolvedDataset;
        } catch (IOException exception) {
            throw invalidDatasetPath();
        }
    }

    private LocalKnowledgeImportVO importDataset(
            Path dataRoot,
            LocalKnowledgeManifest.Entry entry
    ) {
        try {
            Path dataset = resolveDataset(dataRoot, entry);
            String joinedText = readJoinedText(dataset);
            LegalDocument source = upsertSource(entry, joinedText);
            LocalKnowledgeManifest.VersionMetadata metadata =
                    entry.versionMetadata();
            LegacyIngestionJobView job = metadata.isEmpty()
                    ? ingestionService.importLegacy(source.getId())
                    : ingestionService.importLegacy(source.getId(), metadata);
            return toResult(entry, job);
        } catch (LegacyKnowledgeIngestionException exception) {
            LOGGER.warn(
                    "Local knowledge ingestion failed: key={}, file={}",
                    entry.key(),
                    entry.file());
            return toFailedResult(entry, exception.getJob());
        } catch (RuntimeException exception) {
            LOGGER.warn(
                    "Local knowledge dataset import failed: key={}, file={}",
                    entry.key(),
                    entry.file());
            return toFailedResult(entry, null);
        }
    }

    private Path resolveDataRoot(Path dataRoot) {
        if (dataRoot == null) {
            throw invalidDataRoot();
        }
        try {
            Path resolvedRoot = dataRoot.toRealPath();
            if (!Files.isDirectory(resolvedRoot)) {
                throw invalidDataRoot();
            }
            return resolvedRoot;
        } catch (IOException exception) {
            throw invalidDataRoot();
        }
    }

    private String readJoinedText(Path dataset) {
        List<LocalArticle> articles;
        try {
            articles = objectMapper.readValue(
                    dataset.toFile(),
                    new TypeReference<List<LocalArticle>>() {
                    });
        } catch (IOException exception) {
            throw invalidArticle();
        }
        if (articles == null || articles.isEmpty()) {
            throw invalidArticle();
        }

        List<String> rendered = new ArrayList<>(articles.size());
        for (LocalArticle article : articles) {
            if (article == null
                    || !StringUtils.hasText(article.id())
                    || !StringUtils.hasText(article.title())
                    || (!StringUtils.hasText(article.content())
                    && !StringUtils.hasText(article.fullText()))) {
                throw invalidArticle();
            }
            rendered.add(article.render());
        }
        return String.join("\n\n", rendered);
    }

    private LegalDocument upsertSource(
            LocalKnowledgeManifest.Entry entry,
            String joinedText
    ) {
        String groupCode = "local-json:" + entry.key();
        LegalDocument source = selectSource(groupCode);
        if (source == null) {
            source = new LegalDocument();
            source.setGroupCode(groupCode);
        }
        applySourceFields(source, entry, joinedText);
        if (source.getId() == null) {
            try {
                legalDocumentMapper.insert(source);
            } catch (DuplicateKeyException race) {
                source = selectSource(groupCode);
                if (source == null) {
                    throw race;
                }
                applySourceFields(source, entry, joinedText);
                legalDocumentMapper.updateById(source);
            }
        } else {
            legalDocumentMapper.updateById(source);
        }
        if (source.getId() == null) {
            throw new IllegalStateException(
                    "Local dataset source id is unavailable");
        }
        return source;
    }

    private LegalDocument selectSource(String groupCode) {
        return legalDocumentMapper.selectOne(
                new LambdaQueryWrapper<LegalDocument>()
                        .eq(LegalDocument::getGroupCode, groupCode)
                        .last("LIMIT 1"));
    }

    private void applySourceFields(
            LegalDocument source,
            LocalKnowledgeManifest.Entry entry,
            String joinedText
    ) {
        source.setSourceTitle(entry.title());
        source.setSourceUrl(null);
        source.setDocType(entry.docType());
        source.setTopicTags(entry.topics());
        source.setEffectiveStatus(entry.effectiveStatus());
        source.setStatus("active");
        source.setRawText(joinedText);
    }

    private LocalKnowledgeImportVO toResult(
            LocalKnowledgeManifest.Entry entry,
            LegacyIngestionJobView job
    ) {
        return new LocalKnowledgeImportVO(
                entry.key(),
                entry.file(),
                job.status(),
                job.jobKey(),
                valueOrZero(job.documentId()),
                valueOrZero(job.documentVersionId()),
                valueOrZero(job.chunksTotal()),
                valueOrZero(job.chunksIndexed()));
    }

    private LocalKnowledgeImportVO toFailedResult(
            LocalKnowledgeManifest.Entry entry,
            LegacyIngestionJobView job
    ) {
        if (job != null) {
            return new LocalKnowledgeImportVO(
                    entry.key(),
                    entry.file(),
                    "FAILED",
                    job.jobKey(),
                    valueOrZero(job.documentId()),
                    valueOrZero(job.documentVersionId()),
                    valueOrZero(job.chunksTotal()),
                    valueOrZero(job.chunksIndexed()));
        }
        return new LocalKnowledgeImportVO(
                entry.key(),
                entry.file(),
                "FAILED",
                null,
                0,
                0,
                0,
                0);
    }

    private long valueOrZero(Long value) {
        return value == null ? 0 : value;
    }

    private int valueOrZero(Integer value) {
        return value == null ? 0 : value;
    }

    private ApiOperationException invalidDataRoot() {
        return new ApiOperationException(
                400, "Local dataset directory is invalid");
    }

    private ApiOperationException invalidDatasetPath() {
        return new ApiOperationException(
                400, "Local dataset path is invalid");
    }

    private ApiOperationException invalidArticle() {
        return new ApiOperationException(
                400, "Local dataset article is invalid");
    }

    public record LocalArticle(
            String id,
            String title,
            String content,
            @JsonProperty("full_text") String fullText
    ) {
        public String render() {
            String value = StringUtils.hasText(fullText)
                    ? fullText.trim()
                    : content.trim();
            return value;
        }
    }
}
