package com.laborlaw.ragkbdemo.rag.generation;

import com.laborlaw.ragkbdemo.agent.api.RequestBudget;

public interface ChatGenerationGateway {

    ChatGenerationResponse generate(ChatGenerationRequest request);

    /** Supply a distinct requestId per stage and share the ask budget across stages. */
    default ChatGenerationResponse generate(ChatGenerationRequest request, RequestBudget budget) {
        return generate(request);
    }
}
