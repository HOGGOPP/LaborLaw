package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public interface RetrievalCandidateGateway {
    record SearchSpec(int limit, String keywords, double vectorMinScore) {
        boolean hybrid() { return keywords != null; }
    }

    List<RetrievalCandidate> search(List<Double> vector, SearchSpec spec);
}
