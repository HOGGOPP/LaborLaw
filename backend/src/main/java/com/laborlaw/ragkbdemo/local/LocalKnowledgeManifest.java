package com.laborlaw.ragkbdemo.local;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;

@Component
public class LocalKnowledgeManifest {

    private static final String MANIFEST_RESOURCE =
            "local-knowledge-manifest.json";

    private final List<Entry> entries;

    @Autowired
    public LocalKnowledgeManifest(ObjectMapper objectMapper) {
        this(load(objectMapper));
    }

    public LocalKnowledgeManifest(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    public List<Entry> entries() {
        return entries;
    }

    private static List<Entry> load(ObjectMapper objectMapper) {
        ObjectMapper reader = objectMapper.copy().findAndRegisterModules();
        try (InputStream input = new ClassPathResource(
                MANIFEST_RESOURCE).getInputStream()) {
            return reader.readValue(
                    input,
                    new TypeReference<List<Entry>>() {
                    });
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Local knowledge manifest could not be loaded",
                    exception);
        }
    }

    public record Entry(
            String key,
            String file,
            String title,
            String docType,
            String topics,
            String effectiveStatus,
            String versionLabel,
            LocalDate publishedDate,
            LocalDate effectiveFrom,
            LocalDate effectiveTo
    ) {
        public Entry {
            if (effectiveFrom != null
                    && effectiveTo != null
                    && effectiveTo.isBefore(effectiveFrom)) {
                throw new IllegalArgumentException(
                        "effectiveTo must not be before effectiveFrom");
            }
        }

        public Entry(
                String key,
                String file,
                String title,
                String docType,
                String topics,
                String effectiveStatus
        ) {
            this(key, file, title, docType, topics, effectiveStatus,
                    null, null, null, null);
        }

        public VersionMetadata versionMetadata() {
            return new VersionMetadata(
                    versionLabel, publishedDate, effectiveFrom, effectiveTo);
        }
    }

    public record VersionMetadata(
            String versionLabel,
            LocalDate publishedDate,
            LocalDate effectiveFrom,
            LocalDate effectiveTo
    ) {
        public static final VersionMetadata EMPTY =
                new VersionMetadata(null, null, null, null);

        public VersionMetadata {
            if (effectiveFrom != null
                    && effectiveTo != null
                    && effectiveTo.isBefore(effectiveFrom)) {
                throw new IllegalArgumentException(
                        "effectiveTo must not be before effectiveFrom");
            }
        }

        public boolean isEmpty() {
            return !StringUtils.hasText(versionLabel)
                    && publishedDate == null
                    && effectiveFrom == null
                    && effectiveTo == null;
        }
    }
}
