package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.util.List;

@FunctionalInterface
public interface RetrievalCandidateGateway {
    record SearchSpec(int limit, String keywords, double vectorMinScore) {
        boolean hybrid() { return keywords != null; }
    }

    List<RetrievalCandidate> search(List<Double> vector, SearchSpec spec);

    default List<RetrievalCandidate> search(List<Double> vector, SearchSpec spec, RequestBudget budget) {
        checkBudget(budget);
        List<RetrievalCandidate> result = search(vector, spec);
        checkBudget(budget);
        return result;
    }

    static void checkBudget(RequestBudget budget) {
        if (budget == null) return; // Legacy callers have only the configured ES timeout.
        if (Thread.currentThread().isInterrupted()) {
            throw new RagRetrievalException("SEARCH_CANCELLED", "retrieval was cancelled");
        }
        if (budget.remainingMillis() == 0) {
            throw new RagRetrievalException("SEARCH_TIMEOUT", "retrieval request budget exhausted");
        }
    }
}
