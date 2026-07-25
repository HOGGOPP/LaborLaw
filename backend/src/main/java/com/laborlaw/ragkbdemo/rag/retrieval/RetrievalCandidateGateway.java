package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public interface RetrievalCandidateGateway {
    List<RetrievalCandidate> search(List<Double> vector, int candidateLimit);
}
