package com.laborlaw.ragkbdemo.rag.retrieval;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RagRetrievalDomainTest {

    @Test
    void normalizesAndAcceptsValidRequest() {
        RagRetrievalRequest request = new RagRetrievalRequest(
                "  公司拖欠工资怎么办？  ", 5, 0.65, " CN ", LocalDate.of(2026, 7, 24));

        assertThat(request.question()).isEqualTo("公司拖欠工资怎么办？");
        assertThat(request.jurisdictionCode()).isEqualTo("CN");
    }

    @Test
    void rejectsInvalidRequestBounds() {
        LocalDate date = LocalDate.of(2026, 7, 24);
        assertThatThrownBy(() -> new RagRetrievalRequest(" ", 5, 0.5, "CN", date))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("question must not be blank");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 0, 0.5, "CN", date))
                .hasMessage("topK must be between 1 and 10");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 11, 0.5, "CN", date))
                .hasMessage("topK must be between 1 and 10");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, -0.01, "CN", date))
                .hasMessage("minScore must be between 0 and 1");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 1.01, "CN", date))
                .hasMessage("minScore must be between 0 and 1");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 0.5, " ", date))
                .hasMessage("jurisdictionCode must not be blank");
        assertThatThrownBy(() -> new RagRetrievalRequest("q", 5, 0.5, "CN", null))
                .hasMessage("asOfDate must not be null");
    }

    @Test
    void resultDefensivelyCopiesHitsAndRequiresSafeDiagnostic() {
        List<RagRetrievalHit> mutable = new ArrayList<>();
        mutable.add(hit(1L));
        RagRetrievalResult result = new RagRetrievalResult(mutable, false, null);
        mutable.clear();

        assertThat(result.hits()).hasSize(1);
        assertThatThrownBy(() -> result.hits().add(hit(2L)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new RagRetrievalResult(List.of(), true, " "))
                .hasMessage("diagnosticCode is required for degraded results");
    }

    private RagRetrievalHit hit(Long id) {
        return new RagRetrievalHit(
                id, 10L, 0.9, "劳动合同法", "LAW", "第一章", "第一条",
                "https://example.test/law", "引用", 1,
                LocalDate.of(2020, 1, 1), null);
    }
}
