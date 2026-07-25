package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.exception.EsOperationException;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ExistingEmbeddingGateway implements EmbeddingGateway {
    private final EsIndexService esIndexService;

    public ExistingEmbeddingGateway(EsIndexService esIndexService) {
        this.esIndexService = esIndexService;
    }

    @Override
    public List<Double> embed(String question) {
        try {
            List<Double> vector = esIndexService.embedText(question);
            int expected = expectedDimension();
            if (vector == null || vector.size() < expected) {
                throw new RagRetrievalException(
                        "EMBEDDING_DIMENSION_MISMATCH",
                        "embedding dimension is smaller than the index dimension");
            }
            if (vector.size() == expected) {
                return List.copyOf(vector);
            }
            return List.copyOf(vector.subList(0, expected));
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
