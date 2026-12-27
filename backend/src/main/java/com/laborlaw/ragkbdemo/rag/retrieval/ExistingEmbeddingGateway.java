package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.exception.EsOperationException;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import com.laborlaw.ragkbdemo.support.EmbeddingVectorValidator;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Supplier;

@Component
public class ExistingEmbeddingGateway implements EmbeddingGateway {
    private final EsIndexService esIndexService;

    public ExistingEmbeddingGateway(EsIndexService esIndexService) {
        this.esIndexService = esIndexService;
    }

    @Override
    public List<Double> embed(String question) {
        return validatedEmbedding(() -> esIndexService.embedText(question));
    }

    @Override
    public List<Double> embed(String question, RequestBudget budget) {
        return validatedEmbedding(() -> esIndexService.embedText(question, budget));
    }

    private List<Double> validatedEmbedding(Supplier<List<Double>> load) {
        try {
            List<Double> vector = load.get();
            int expected = expectedDimension();
            if (!EmbeddingVectorValidator.hasExpectedDimension(vector, expected)) {
                throw new RagRetrievalException(
                        "EMBEDDING_DIMENSION_MISMATCH",
                        "embedding dimension does not match the index dimension");
            }
            if (!EmbeddingVectorValidator.hasOnlyFiniteValues(vector)) {
                throw new RagRetrievalException(
                        "EMBEDDING_INVALID_VALUE",
                        "embedding contains a non-finite value");
            }
            return List.copyOf(vector);
        } catch (RagRetrievalException ex) {
            throw ex;
        } catch (IllegalArgumentException ex) {
            throw new RagRetrievalException(
                    "SEARCH_CONFIGURATION_ERROR",
                    "embedding service is not configured correctly");
        } catch (EsOperationException | IllegalStateException ex) {
            throw new RagRetrievalException(
                    "EMBEDDING_UNAVAILABLE", "embedding service is unavailable", ex);
        }
    }

    @Override
    public int expectedDimension() {
        return esIndexService.contentVectorDimension();
    }
}
