package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAccountRegistry;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.config.WebMvcConfig;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.ingestion.LegacyIngestionJobView;
import com.laborlaw.ragkbdemo.ingestion.LegacyKnowledgeIngestionException;
import com.laborlaw.ragkbdemo.service.LegacyKnowledgeIngestionService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDateTime;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LegacyKnowledgeIngestionController.class)
@Import({
        WebMvcConfig.class,
        AdminAccountRegistry.class,
        AdminAccessInterceptor.class,
        AdminAuditInterceptor.class
})
@TestPropertySource(properties =
        "app.admin.accounts=editor|local-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE")
class LegacyKnowledgeIngestionControllerTest {

    private static final String JOB_KEY =
            "01JZZZZZZZZZZZZZZZZZZZZZZZ";
    private static final String ADMIN_TOKEN =
            "local-admin-token";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LegacyKnowledgeIngestionService service;

    @MockitoSpyBean
    private AdminAccessInterceptor adminAccessInterceptor;

    @MockitoSpyBean
    private AdminAuditInterceptor adminAuditInterceptor;

    @Test
    void postReturnsUnifiedSuccessfulJob() throws Exception {
        when(service.importLegacy(7L)).thenReturn(successfulView());

        mockMvc.perform(post(
                        "/api/admin/knowledge/imports/legacy/{legacyDocumentId}",
                        7L)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.job_key").value(JOB_KEY))
                .andExpect(jsonPath("$.data.legacy_document_id").value(7))
                .andExpect(jsonPath("$.data.document_version_id").value(22))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
    }

    @Test
    void getReturnsUnifiedJobStatus() throws Exception {
        when(service.getStatus(JOB_KEY)).thenReturn(successfulView());

        mockMvc.perform(get(
                        "/api/admin/knowledge/imports/{jobKey}",
                        JOB_KEY)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.job_key").value(JOB_KEY))
                .andExpect(jsonPath("$.data.legacy_document_id").value(7))
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"));
    }

    @Test
    void postRejectsNonPositiveLegacyDocumentId() throws Exception {
        mockMvc.perform(post(
                        "/api/admin/knowledge/imports/legacy/{legacyDocumentId}",
                        0)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.data").doesNotExist());

        verifyNoInteractions(service);
    }

    @Test
    void getRejectsUnsafeJobKey() throws Exception {
        mockMvc.perform(get(
                        "/api/admin/knowledge/imports/{jobKey}",
                        "not-a-safe-job-key")
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.data").doesNotExist());

        verifyNoInteractions(service);
    }

    @Test
    void getMapsMissingJobToNotFound() throws Exception {
        when(service.getStatus(JOB_KEY)).thenThrow(
                new ApiOperationException(404, "Ingestion job not found"));

        mockMvc.perform(get(
                        "/api/admin/knowledge/imports/{jobKey}",
                        JOB_KEY)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message")
                        .value("Ingestion job not found"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void postMapsIngestionFailureToSafeServiceUnavailableBody()
            throws Exception {
        LegacyIngestionJobView failedJob = failedView();
        when(service.importLegacy(7L)).thenThrow(
                new LegacyKnowledgeIngestionException(
                        503,
                        "INGESTION_EMBEDDING_UNAVAILABLE",
                        "Ingestion service temporarily unavailable",
                        failedJob));

        MvcResult result = mockMvc.perform(post(
                        "/api/admin/knowledge/imports/legacy/{legacyDocumentId}",
                        7L)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message")
                        .value("Ingestion service temporarily unavailable"))
                .andExpect(jsonPath("$.data.job_key").value(JOB_KEY))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.error_code")
                        .value("INGESTION_EMBEDDING_UNAVAILABLE"))
                .andReturn();

        String body = result.getResponse().getContentAsString()
                .toLowerCase(Locale.ROOT);
        assertThat(body)
                .doesNotContain("content")
                .doesNotContain("vector")
                .doesNotContain("credential")
                .doesNotContain("provider")
                .doesNotContain("authorization")
                .doesNotContain("api_key")
                .doesNotContain("local-admin-token");
    }

    @Test
    void postMapsSanitizedPersistenceFailureToInternalServerError()
            throws Exception {
        when(service.importLegacy(7L)).thenThrow(
                new LegacyKnowledgeIngestionException(
                        500,
                        null,
                        "Ingestion persistence operation failed",
                        null));

        MvcResult result = mockMvc.perform(post(
                        "/api/admin/knowledge/imports/legacy/{legacyDocumentId}",
                        7L)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value(
                        "Ingestion persistence operation failed"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(
                        "database-password-provider-body-marker");
    }

    @Test
    void postRejectsMissingAdminToken() throws Exception {
        mockMvc.perform(post(
                        "/api/admin/knowledge/imports/legacy/{legacyDocumentId}",
                        7L))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        verifyNoInteractions(service);
    }

    @Test
    void getRejectsWrongAdminToken() throws Exception {
        mockMvc.perform(get(
                        "/api/admin/knowledge/imports/{jobKey}",
                        JOB_KEY)
                        .header("X-Admin-Token", "wrong-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        verifyNoInteractions(service);
    }

    @Test
    void adminRoutesPassThroughAccessAndAuditInterceptors()
            throws Exception {
        when(service.getStatus(JOB_KEY)).thenReturn(successfulView());

        mockMvc.perform(get(
                        "/api/admin/knowledge/imports/{jobKey}",
                        JOB_KEY)
                        .header("X-Admin-Token", ADMIN_TOKEN))
                .andExpect(status().isOk());

        verify(adminAccessInterceptor, atLeastOnce()).preHandle(
                argThat(request -> isImportAdminPath(request)),
                any(),
                any());
        verify(adminAuditInterceptor, atLeastOnce()).afterCompletion(
                argThat(request -> isImportAdminPath(request)),
                any(),
                any(),
                any());
    }

    private boolean isImportAdminPath(HttpServletRequest request) {
        return request.getRequestURI().startsWith(
                "/api/admin/knowledge/imports/");
    }

    private LegacyIngestionJobView successfulView() {
        return new LegacyIngestionJobView(
                JOB_KEY,
                7L,
                11L,
                22L,
                "SUCCEEDED",
                1,
                3,
                3,
                null,
                LocalDateTime.of(2026, 7, 24, 9, 0),
                LocalDateTime.of(2026, 7, 24, 9, 1),
                LocalDateTime.of(2026, 7, 24, 9, 2));
    }

    private LegacyIngestionJobView failedView() {
        return new LegacyIngestionJobView(
                JOB_KEY,
                7L,
                11L,
                22L,
                "FAILED",
                1,
                3,
                0,
                "INGESTION_EMBEDDING_UNAVAILABLE",
                LocalDateTime.of(2026, 7, 24, 9, 0),
                LocalDateTime.of(2026, 7, 24, 9, 1),
                LocalDateTime.of(2026, 7, 24, 9, 2));
    }
}
