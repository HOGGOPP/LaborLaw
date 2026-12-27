package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAccountRegistry;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.config.WebMvcConfig;
import com.laborlaw.ragkbdemo.service.KnowledgeReindexService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(KnowledgeReindexController.class)
@Import({
        WebMvcConfig.class,
        AdminAccountRegistry.class,
        AdminAccessInterceptor.class,
        AdminAuditInterceptor.class
})
@TestPropertySource(properties = {
        "app.admin.accounts=editor|reindex-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE",
        "rag.ai.elasticsearch.reindex-enabled=true"
})
class KnowledgeReindexControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    KnowledgeReindexService reindexService;

    @MockitoSpyBean
    AdminAccessInterceptor adminAccessInterceptor;

    @MockitoSpyBean
    AdminAuditInterceptor adminAuditInterceptor;

    @Test
    void reindexesConfiguredTargetIndexWithAdminAuth() throws Exception {
        when(reindexService.reindexAll()).thenReturn(
                new KnowledgeReindexService.ReindexSummary(
                        "legal_knowledge_index_v2",
                        8,
                        8,
                        0,
                        120,
                        120,
                        List.of()));

        mockMvc.perform(post("/api/admin/knowledge/reindex")
                        .header("X-Admin-Token", "reindex-admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.targetIndex").value("legal_knowledge_index_v2"))
                .andExpect(jsonPath("$.data.documentsSucceeded").value(8))
                .andExpect(jsonPath("$.data.chunksIndexed").value(120));

        verify(reindexService).reindexAll();
        verify(adminAccessInterceptor, atLeastOnce()).preHandle(
                argThat(this::isReindexPath), any(), any());
        verify(adminAuditInterceptor, atLeastOnce()).afterCompletion(
                argThat(this::isReindexPath), any(), any(), any());
    }

    @Test
    void requiresExistingAdminWriteAuthentication() throws Exception {
        mockMvc.perform(post("/api/admin/knowledge/reindex"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        verifyNoInteractions(reindexService);
    }

    private boolean isReindexPath(HttpServletRequest request) {
        return "/api/admin/knowledge/reindex".equals(request.getRequestURI());
    }
}
