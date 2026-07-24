package com.laborlaw.ragkbdemo.rag.retrieval;

import java.util.List;

public interface EmbeddingGateway {
    List<Double> embed(String question);

    int expectedDimension();
}
