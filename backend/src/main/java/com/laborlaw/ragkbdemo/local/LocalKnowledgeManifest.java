package com.laborlaw.ragkbdemo.local;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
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
        try (InputStream input = new ClassPathResource(
                MANIFEST_RESOURCE).getInputStream()) {
            return objectMapper.readValue(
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
            String effectiveStatus
    ) {
    }
}
