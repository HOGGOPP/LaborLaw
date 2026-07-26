package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.service.QaSessionHistoryService;
import com.laborlaw.ragkbdemo.vo.PageVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryItemVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryCitationVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class QaSessionHistoryControllerTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String RAW_TOKEN = "raw-session-token";
    private QaSessionHistoryService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(QaSessionHistoryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new QaSessionHistoryController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void returnsCurrentSessionAnswersAtThePublicPath() throws Exception {
        when(service.page(eq(SESSION_ID), eq(RAW_TOKEN), eq(1L), eq(10L))).thenReturn(page());

        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", RAW_TOKEN)
                        .param("page_no", "1")
                        .param("page_size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.records[0].answerId").value("ANSWER_PUBLIC_ID"));
    }

    @Test
    void neverSerializesInternalCitationForeignKeys() throws Exception {
        when(service.page(eq(SESSION_ID), eq(RAW_TOKEN), eq(1L), eq(10L))).thenReturn(page());

        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", RAW_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].citations[0].citationNo").value(1))
                .andExpect(jsonPath("$.data.records[0].citations[0].chunkRefId").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].citations[0].documentVersionId").doesNotExist());
    }
    @Test
    void mapsMissingAndMismatchedTokensWithoutExposingDetails() throws Exception {
        when(service.page(eq(SESSION_ID), eq(null), anyLong(), anyLong()))
                .thenThrow(new ApiOperationException(401, "Session token is required"));
        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID))
                .andExpect(status().isUnauthorized());

        when(service.page(eq(SESSION_ID), eq("wrong-token"), anyLong(), anyLong()))
                .thenThrow(new ApiOperationException(403, "Session access denied"));
        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", "wrong-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsInvalidPageParametersBeforeCallingTheService() throws Exception {
        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", RAW_TOKEN)
                        .param("page_no", "0"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", RAW_TOKEN)
                        .param("page_size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void doesNotReintroduceGlobalRecordOrCitationEndpoints() throws Exception {
        MockMvc publicOnly = MockMvcBuilders.standaloneSetup(new QaSessionHistoryController(service)).build();
        publicOnly.perform(get("/api/qa/records")).andExpect(status().isNotFound());
        publicOnly.perform(get("/api/qa/citations")).andExpect(status().isNotFound());
    }

    private PageVO<QaSessionHistoryItemVO> page() {
        QaSessionHistoryItemVO item = new QaSessionHistoryItemVO("ANSWER_PUBLIC_ID", 1,
                "redacted question", "COMPLETED", null, List.of(new QaSessionHistoryCitationVO(1, "source", "label", "section", "article", "quote", "https://example.test/law", null)), false, null,
                LocalDateTime.of(2026, 7, 26, 9, 0), LocalDateTime.of(2026, 7, 26, 9, 1));
        return new PageVO<>(List.of(item), 1L, 1L, 10L, 1L);
    }
}