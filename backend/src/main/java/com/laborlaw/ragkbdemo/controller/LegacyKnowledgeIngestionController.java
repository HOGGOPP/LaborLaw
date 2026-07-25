package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.service.LegacyKnowledgeIngestionService;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/knowledge/imports")
public class LegacyKnowledgeIngestionController {

    private static final String SAFE_JOB_KEY_PATTERN =
            "[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}";

    private final LegacyKnowledgeIngestionService service;

    public LegacyKnowledgeIngestionController(
            LegacyKnowledgeIngestionService service
    ) {
        this.service = service;
    }

    @PostMapping("/legacy/{legacyDocumentId}")
    public ApiResponse<LegacyIngestionJobView> importLegacy(
            @PathVariable long legacyDocumentId
    ) {
        if (legacyDocumentId <= 0) {
            throw new ApiOperationException(
                    400, "Legacy document id must be positive");
        }
        return ApiResponse.success(
                service.importLegacy(legacyDocumentId));
    }

    @GetMapping("/{jobKey}")
    public ApiResponse<LegacyIngestionJobView> status(
            @PathVariable String jobKey
    ) {
        if (jobKey == null || !jobKey.matches(SAFE_JOB_KEY_PATTERN)) {
            throw new ApiOperationException(
                    400, "Ingestion job key format is invalid");
        }
        return ApiResponse.success(service.getStatus(jobKey));
    }
}
