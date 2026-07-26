package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.service.QaSessionHistoryService;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import com.laborlaw.ragkbdemo.vo.PageVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryItemVO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/qa/sessions")
public class QaSessionHistoryController {
    private final QaSessionHistoryService service;

    public QaSessionHistoryController(QaSessionHistoryService service) {
        this.service = service;
    }

    @GetMapping("/{sessionId}/answers")
    public ApiResponse<PageVO<QaSessionHistoryItemVO>> page(
            @PathVariable String sessionId,
            @RequestHeader(value = "X-QA-Session-Token", required = false) String token,
            @RequestParam(value = "page_no", defaultValue = "1") long pageNo,
            @RequestParam(value = "page_size", defaultValue = "10") long pageSize) {
        if (pageNo < 1 || pageSize < 1 || pageSize > 100) {
            throw new ApiOperationException(400, "Page parameters are invalid");
        }
        return ApiResponse.success(service.page(sessionId, token, pageNo, pageSize));
    }
}