package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ReciprocalRankFusion {
    private static final int K = 60;

    private ReciprocalRankFusion() {}

    static List<RetrievalCandidate> fuse(List<RetrievalCandidate> vectors,
                                         List<RetrievalCandidate> lexical) {
        Map<Long, RetrievalCandidate> fused = new HashMap<>();
        for (var ranking : List.of(vectors, lexical)) {
            Set<Long> seen = new HashSet<>();
            int rank = 0;
            for (var candidate : ranking) {
                if (!seen.add(candidate.chunkRefId())) continue;
                double contribution = 1.0 / (K + ++rank);
                fused.merge(candidate.chunkRefId(), candidate.withScore(contribution),
                        (first, next) -> first.withScore(first.score() + next.score()));
            }
        }
        return fused.values().stream()
                .sorted(Comparator.comparingDouble(RetrievalCandidate::score).reversed()
                        .thenComparing(RetrievalCandidate::chunkRefId))
                .toList();
    }
}
