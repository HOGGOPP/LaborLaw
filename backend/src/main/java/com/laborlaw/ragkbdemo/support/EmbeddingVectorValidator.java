package com.laborlaw.ragkbdemo.support;

import java.util.List;

public final class EmbeddingVectorValidator {
    private EmbeddingVectorValidator() {
    }

    public static boolean hasExpectedDimension(
            List<Double> vector,
            int expectedDimension
    ) {
        return expectedDimension > 0
                && vector != null
                && vector.size() == expectedDimension;
    }

    public static boolean hasOnlyFiniteValues(List<Double> vector) {
        return vector != null
                && vector.stream().allMatch(value ->
                value != null && Double.isFinite(value));
    }
}
