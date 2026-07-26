package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAccountRegistry;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.config.WebMvcConfig;
import com.laborlaw.ragkbdemo.local.LocalKnowledgeDatasetService;
import com.laborlaw.ragkbdemo.vo.LocalKnowledgeImportVO;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LocalKnowledgeImportController.class)
@Import({
        WebMvcConfig.class,
        AdminAccountRegistry.class,
        AdminAccessInterceptor.class,
        AdminAuditInterceptor.class
})
@TestPropertySource(properties = {
        "app.admin.accounts=editor|local-admin-token|KNOWLEDGE_READ,KNOWLEDGE_WRITE",
        "local.knowledge.import-enabled=true",
        "local.knowledge.data-dir=fixed-test-data"
})
class LocalKnowledgeImportControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    LocalKnowledgeDatasetService service;

    @MockitoSpyBean
    AdminAccessInterceptor adminAccessInterceptor;

    @MockitoSpyBean
    AdminAuditInterceptor adminAuditInterceptor;

    @Test
    void importsFromConfiguredDirectoryWithoutRequestPath()
            throws Exception {
        when(service.importAll(Path.of("fixed-test-data"))).thenReturn(
                List.of(new LocalKnowledgeImportVO(
                        "labor-law",
                        "LaborLaw.json",
                        "SUCCEEDED",
                        "01JZZZZZZZZZZZZZZZZZZZZZZZ",
                        11L,
                        22L,
                        3,
                        3)));

        mockMvc.perform(post("/api/admin/local/knowledge/import")
                        .header("X-Admin-Token", "local-admin-token")
                        .param("path", "../secret")
                        .contentType("application/json")
                        .content("{\"path\":\"C:/secret\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].key")
                        .value("labor-law"))
                .andExpect(jsonPath("$.data[0].file")
                        .value("LaborLaw.json"))
                .andExpect(jsonPath("$.data[0].status")
                        .value("SUCCEEDED"))
                .andExpect(jsonPath("$.data[0].jobKey")
                        .value("01JZZZZZZZZZZZZZZZZZZZZZZZ"))
                .andExpect(jsonPath("$.data[0].documentVersionId")
                        .value(22));

        verify(service).importAll(Path.of("fixed-test-data"));
        verify(adminAccessInterceptor, atLeastOnce()).preHandle(
                argThat(this::isLocalImportPath),
                any(),
                any());
        verify(adminAuditInterceptor, atLeastOnce()).afterCompletion(
                argThat(this::isLocalImportPath),
                any(),
                any(),
                any());
    }

    @Test
    void requiresExistingAdminWriteAuthentication() throws Exception {
        mockMvc.perform(post("/api/admin/local/knowledge/import"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        verifyNoInteractions(service);
    }

    @Test
    void endpointIsDisabledUnlessExplicitlyEnabled() {
        ConditionalOnProperty gate =
                LocalKnowledgeImportController.class.getAnnotation(
                        ConditionalOnProperty.class);

        assertThat(gate).isNotNull();
        assertThat(gate.name())
                .containsExactly("local.knowledge.import-enabled");
        assertThat(gate.havingValue()).isEqualTo("true");
        assertThat(gate.matchIfMissing()).isFalse();
        assertThat(LocalKnowledgeImportController.class
                .getDeclaredMethods())
                .filteredOn(method -> method.getName().equals("importAll"))
                .singleElement()
                .satisfies(method ->
                        assertThat(method.getParameterCount()).isZero());
    }

    private boolean isLocalImportPath(HttpServletRequest request) {
        return request.getRequestURI().equals(
                "/api/admin/local/knowledge/import");
    }
}
