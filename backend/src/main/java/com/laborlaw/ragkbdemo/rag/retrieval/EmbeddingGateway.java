package com.laborlaw.ragkbdemo.rag.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

import java.util.List;

public interface EmbeddingGateway {
    List<Double> embed(String question);

    default List<Double> embed(String question, RequestBudget budget) {
        return embed(question);
    }

    int expectedDimension();
}
