package com.laborlaw.ragkbdemo.contract.retrieval;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalRequest;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;

/** Review-only search boundary. Each invocation consumes one query slot, including failures. */
@FunctionalInterface
public interface ContractRetrieval {
    int TOP_K = 5;

    RagRetrievalResult retrieve(RagRetrievalRequest request, RequestBudget budget);
}
