package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.local.LocalKnowledgeDatasetService;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import com.laborlaw.ragkbdemo.vo.LocalKnowledgeImportVO;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.List;

@RestController
@RequestMapping("/api/admin/local/knowledge")
@ConditionalOnProperty(
        name = "local.knowledge.import-enabled",
        havingValue = "true")
public class LocalKnowledgeImportController {

    private final LocalKnowledgeDatasetService service;
    private final String dataDir;

    public LocalKnowledgeImportController(
            LocalKnowledgeDatasetService service,
            @Value("${local.knowledge.data-dir}") String dataDir
    ) {
        this.service = service;
        this.dataDir = dataDir;
    }

    @PostMapping("/import")
    public ApiResponse<List<LocalKnowledgeImportVO>> importAll() {
        return ApiResponse.success(
                service.importAll(Path.of(dataDir)));
    }
}
