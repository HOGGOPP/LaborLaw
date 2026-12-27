package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.service.KnowledgeReindexService;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/knowledge")
@ConditionalOnProperty(
        name = "rag.ai.elasticsearch.reindex-enabled",
        havingValue = "true")
public class KnowledgeReindexController {

    private final KnowledgeReindexService reindexService;

    public KnowledgeReindexController(KnowledgeReindexService reindexService) {
        this.reindexService = reindexService;
    }

    @PostMapping("/reindex")
    public ApiResponse<KnowledgeReindexService.ReindexSummary> reindexAll() {
        return ApiResponse.success(reindexService.reindexAll());
    }
}
