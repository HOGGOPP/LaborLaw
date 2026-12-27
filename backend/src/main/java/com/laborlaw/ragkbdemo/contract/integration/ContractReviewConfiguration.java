package com.laborlaw.ragkbdemo.contract.integration;

import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.audit.DefaultContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.audit.ParagraphValidityChecker;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.contract.extract.DefaultClauseExtractor;
import com.laborlaw.ragkbdemo.contract.privacy.DefaultContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrieval;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrievalAdapter;
import com.laborlaw.ragkbdemo.contract.risk.DefaultContractRiskReviewer;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationGateway;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Composition root for the 3-agent contract review pipeline.
 *
 * <p>Downstream beans are registered only when {@code rag.contract-review.enabled=true}.
 * {@link com.laborlaw.ragkbdemo.contract.web.ContractReviewController},
 * {@link com.laborlaw.ragkbdemo.contract.web.ContractReviewExceptionHandler},
 * {@link ContractReviewProperties}, and
 * {@link com.laborlaw.ragkbdemo.contract.audit.PublicIssueSerializer} ({@code @JsonComponent})
 * remain registered by component scan so disabled deployments still return HTTP 404 cleanly and
 * Jackson always suppresses placeholder {@code level} values on {@code UNVERIFIED} issues.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "rag.contract-review", name = "enabled", havingValue = "true")
public class ContractReviewConfiguration {

    @Bean
    public ContractPrivacyGuard contractPrivacyGuard(QuestionRedactor redactor) {
        return new DefaultContractPrivacyGuard(redactor);
    }

    @Bean
    public ClauseExtractor clauseExtractor() {
        return new DefaultClauseExtractor();
    }

    @Bean
    public ContractRetrieval contractRetrieval(
            RagAiProperties aiProperties,
            ContractReviewProperties reviewProperties,
            EmbeddingGateway embeddingGateway) {
        return new ContractRetrievalAdapter(aiProperties, reviewProperties, embeddingGateway);
    }

    @Bean
    public ContractRiskReviewer contractRiskReviewer(
            ContractRetrieval contractRetrieval,
            ChatGenerationGateway chatGenerationGateway,
            ContractReviewProperties reviewProperties) {
        return new DefaultContractRiskReviewer(contractRetrieval, chatGenerationGateway, reviewProperties);
    }

    @Bean
    public LegalValidityChecker legalValidityChecker(
            KnowledgeDocumentMapper knowledgeDocumentMapper,
            KbDocumentVersionMapper kbDocumentVersionMapper,
            KbChunkRefMapper kbChunkRefMapper,
            KbLegacyImportLinkMapper kbLegacyImportLinkMapper,
            LegalDocumentMapper legalDocumentMapper,
            EsIndexService esIndexService) {
        return new ParagraphValidityChecker(
                knowledgeDocumentMapper,
                kbDocumentVersionMapper,
                kbChunkRefMapper,
                kbLegacyImportLinkMapper,
                legalDocumentMapper,
                esIndexService);
    }

    @Bean
    public ContractComplianceAuditor contractComplianceAuditor() {
        return new DefaultContractComplianceAuditor(ContractRetrieval.TOP_K);
    }
}
