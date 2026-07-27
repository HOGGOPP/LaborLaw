package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.exception.EsOperationException;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExistingEmbeddingGatewayTest {

    @Test
    void rejectsVectorsLongerThanIndexDimension() {
        EsIndexService esIndexService = mock(EsIndexService.class);
        when(esIndexService.contentVectorDimension()).thenReturn(2);
        when(esIndexService.embedText("工资问题")).thenReturn(List.of(0.1, 0.2, 0.3));
        ExistingEmbeddingGateway gateway = new ExistingEmbeddingGateway(esIndexService);

        assertThatThrownBy(() -> gateway.embed("工资问题"))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
    }

    @Test
    void rejectsVectorsShorterThanIndexDimension() {
        EsIndexService esIndexService = mock(EsIndexService.class);
        when(esIndexService.contentVectorDimension()).thenReturn(3);
        when(esIndexService.embedText("工资问题")).thenReturn(List.of(0.1, 0.2));
        ExistingEmbeddingGateway gateway = new ExistingEmbeddingGateway(esIndexService);

        assertThatThrownBy(() -> gateway.embed("工资问题"))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_DIMENSION_MISMATCH");
    }
    @Test
    void rejectsNonFiniteVectorValues() {
        EsIndexService esIndexService = mock(EsIndexService.class);
        when(esIndexService.contentVectorDimension()).thenReturn(2);
        when(esIndexService.embedText("question"))
                .thenReturn(List.of(0.1, Double.NaN));
        ExistingEmbeddingGateway gateway = new ExistingEmbeddingGateway(esIndexService);

        assertThatThrownBy(() -> gateway.embed("question"))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_INVALID_VALUE");
    }



    @Test
    void mapsRuntimeOutageToSafeCode() {
        EsIndexService esIndexService = mock(EsIndexService.class);
        when(esIndexService.embedText("工资问题"))
                .thenThrow(new EsOperationException(503, "upstream response omitted"));
        ExistingEmbeddingGateway gateway = new ExistingEmbeddingGateway(esIndexService);

        assertThatThrownBy(() -> gateway.embed("工资问题"))
                .isInstanceOf(RagRetrievalException.class)
                .extracting(ex -> ((RagRetrievalException) ex).getDiagnosticCode())
                .isEqualTo("EMBEDDING_UNAVAILABLE");
    }

    @Test
    void mapsInvalidEmbeddingEndpointToSafeConfigurationError() {
        EsIndexService esIndexService = mock(EsIndexService.class);
        when(esIndexService.embedText("question"))
                .thenThrow(new IllegalArgumentException(
                        "ftp://user:secret@example.test/embeddings"));
        ExistingEmbeddingGateway gateway = new ExistingEmbeddingGateway(esIndexService);

        assertThatThrownBy(() -> gateway.embed("question"))
                .isInstanceOf(RagRetrievalException.class)
                .satisfies(ex -> {
                    RagRetrievalException retrievalException =
                            (RagRetrievalException) ex;
                    assertThat(retrievalException.getDiagnosticCode())
                            .isEqualTo("SEARCH_CONFIGURATION_ERROR");
                    assertThat(retrievalException.getMessage())
                            .doesNotContain("ftp://", "user", "secret");
                });
    }
}
