package com.laborlaw.ragkbdemo.ingestion.index;

import java.util.List;

public interface KnowledgeIndexGateway {
    void initialize();

    void stage(List<KnowledgeIndexDocument> documents);

    void activate(List<String> documentIds);

    void supersede(List<String> documentIds);

    void delete(List<String> documentIds);
}
