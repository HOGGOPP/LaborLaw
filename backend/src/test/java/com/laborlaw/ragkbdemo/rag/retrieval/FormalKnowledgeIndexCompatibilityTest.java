package com.laborlaw.ragkbdemo.rag.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.ingestion.index.ElasticsearchKnowledgeIndexGateway;
import com.laborlaw.ragkbdemo.ingestion.index.KnowledgeIndexDocument;
import com.laborlaw.ragkbdemo.support.FormalKnowledgeIndexHttpFixture;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FormalKnowledgeIndexCompatibilityTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void writesAndRetrievesOnlyPublishedFormalDocuments() throws Exception {
        try (FormalKnowledgeIndexHttpFixture fixture =
                     FormalKnowledgeIndexHttpFixture.start(objectMapper)) {
            RagAiProperties properties = properties(fixture.baseUrl(), "formal-law-v1", 3);
            ElasticsearchKnowledgeIndexGateway writer =
                    new ElasticsearchKnowledgeIndexGateway(properties, objectMapper);
            ElasticsearchRetrievalCandidateGateway reader =
                    new ElasticsearchRetrievalCandidateGateway(properties, objectMapper);

            writer.initialize();
            writer.stage(List.of(
                    document("published", 11L, 21L, "INGESTING"),
                    document("staging", 12L, 22L, "INGESTING"),
                    document("superseded", 13L, 23L, "INGESTING")));
            writer.activate(List.of("published", "superseded"));
            writer.supersede(List.of("superseded"));

            List<RetrievalCandidate> candidates =
                    reader.search(List.of(0.1, 0.2, 0.3), 10);
            assertThat(candidates).extracting(RetrievalCandidate::chunkRefId)
                    .containsExactlyInAnyOrder(11L, 12L, 13L);
            assertThat(candidates).extracting(RetrievalCandidate::documentStatus)
                    .containsExactlyInAnyOrder("PUBLISHED", "INGESTING", "SUPERSEDED");
            LegalRetrievalService service = new LegalRetrievalService(
                    fixedEmbedding(), (vector, limit) -> candidates);
            RagRetrievalResult result = service.retrieve(new RagRetrievalRequest(
                    "试用期", 5, 0.0, "CN", LocalDate.of(2026, 7, 25)));

            assertThat(result.hits()).extracting(RagRetrievalHit::chunkRefId)
                    .containsExactly(11L);
            assertThat(result.hits().get(0).documentVersionId()).isEqualTo(21L);
            assertThat(fixture.mappingFields()).containsExactlyInAnyOrder(
                    "chunk_ref_id", "document_version_id", "ingestion_job_id",
                    "document_status", "jurisdiction_code", "source_title",
                    "source_label", "section", "article_no", "source_url",
                    "content", "content_vector", "authority_level",
                    "effective_from", "effective_to");
        }
    }

    private RagAiProperties properties(String baseUrl, String index, int dimension) {
        RagAiProperties properties = new RagAiProperties();
        properties.getElasticsearch().setUrl(baseUrl);
        properties.getElasticsearch().setKnowledgeIndex(index);
        properties.getEmbedding().setDimension(dimension);
        return properties;
    }

    private KnowledgeIndexDocument document(
            String esId, long chunkRefId, long versionId, String status) {
        return new KnowledgeIndexDocument(
                esId, chunkRefId, versionId, 31L, status, "CN",
                "Labor Contract Law", "LAW", "Chapter 1", "Article 1",
                "https://example.test/law", "Probation period rules",
                List.of(0.1, 0.2, 0.3), 1, LocalDate.of(2020, 1, 1), null);
    }

    private EmbeddingGateway fixedEmbedding() {
        return new EmbeddingGateway() {
            @Override
            public List<Double> embed(String question) {
                return List.of(0.1, 0.2, 0.3);
            }

            @Override
            public int expectedDimension() {
                return 3;
            }
        };
    }
}
