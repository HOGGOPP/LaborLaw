package com.laborlaw.ragkbdemo.contract.retrieval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.config.RetrievalProperties;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.rag.retrieval.ElasticsearchRetrievalCandidateGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.LegalRetrievalService;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;
import com.laborlaw.ragkbdemo.rag.retrieval.RetrievalCandidateGateway;

import java.util.Objects;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.INDEX_MISMATCH;
import static com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties.TARGET_INDEX;

/** Construct in the review composition root only. Neither private QA implementation becomes a bean. */
public final class ContractRetrievalAdapter implements ContractRetrieval {
    private static final int DIMENSION = 2048;
    private final RagAiProperties ai;
    private final ContractReviewProperties review;
    private final LegalRetrievalService retrieval;

    public ContractRetrievalAdapter(RagAiProperties ai, ContractReviewProperties review, EmbeddingGateway embedding) {
        this.ai = ai;
        this.review = review;
        var source = checkedIndex();
        var copy = new RagAiProperties();
        var es = copy.getElasticsearch();
        es.setUrl(source.getUrl());
        es.setUsername(source.getUsername());
        es.setPassword(source.getPassword());
        es.setKnowledgeIndex(TARGET_INDEX);
        copy.getEmbedding().setDimension(DIMENSION);

        var agent = new AgentProperties();
        agent.setBm25LongQueryEnabled(true);
        var settings = new RetrievalProperties();
        settings.setMode(RetrievalProperties.Mode.HYBRID);
        var gateway = new ElasticsearchRetrievalCandidateGateway(copy, new IndexCheckingMapper(), agent, settings);
        // Use the single-attempt overload. The interface budget guard checks both sides of search,
        // and the review executor interrupts a slow in-flight request at the per-query deadline.
        RetrievalCandidateGateway singleAttempt = gateway::search;
        retrieval = new LegalRetrievalService(Objects.requireNonNull(embedding), singleAttempt, settings);
    }

    private RagAiProperties.Elasticsearch checkedIndex() {
        var es = ai == null ? null : ai.getElasticsearch();
        if (es == null || !TARGET_INDEX.equals(es.getKnowledgeIndex())
                || review == null || !TARGET_INDEX.equals(review.getTargetIndex())) {
            throw INDEX_MISMATCH.failure();
        }
        return es;
    }

    @Override
    public RagRetrievalResult retrieve(RagRetrievalRequest request, RequestBudget budget) {
        checkedIndex();
        if (!"CN".equals(request.jurisdictionCode()) || request.topK() != TOP_K) {
            throw new IllegalArgumentException("expected CN Top-5 review query");
        }
        try {
            var result = retrieval.retrieve(request, Objects.requireNonNull(budget));
            checkedIndex();
            return result;
        } catch (RagRetrievalException ex) {
            // ES also reports missing/incompatible indices as SEARCH_PROTOCOL_ERROR (HTTP 404).
            if ("INDEX_MISMATCH".equals(ex.getDiagnosticCode())
                    || "SEARCH_PROTOCOL_ERROR".equals(ex.getDiagnosticCode())) {
                throw INDEX_MISMATCH.failure();
            }
            throw ex;
        }
    }

    /** The stock gateway discards hit._index on conversion. Check both raw rankings before fusion. */
    private static final class IndexCheckingMapper extends ObjectMapper {
        IndexCheckingMapper() {
            enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
            enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        }

        @Override
        public JsonNode readTree(String json) {
            JsonNode root;
            try {
                root = super.readTree(json);
            } catch (JsonProcessingException ignored) {
                throw malformedResponse();
            }
            // Let the gateway classify ES error bodies, including index_not_found_exception.
            JsonNode rankings = root.path("responses");
            for (JsonNode response : rankings) {
                for (JsonNode hit : response.path("hits").path("hits")) {
                    if (!TARGET_INDEX.equals(hit.path("_index").textValue())) {
                        throw new RagRetrievalException("INDEX_MISMATCH", "unexpected review index");
                    }
                }
            }
            if (!root.has("error") && (!rankings.isArray() || rankings.size() != 2)) throw malformedResponse();
            return root;
        }

        private static RagRetrievalException malformedResponse() {
            return new RagRetrievalException("SEARCH_UNAVAILABLE", "invalid review search response");
        }
    }
}
