package com.laborlaw.ragkbdemo.contract.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict;
import com.laborlaw.ragkbdemo.contract.audit.PublicIssueSerializer;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.contract.pipeline.DefaultContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.retrieval.ContractRetrieval;
import com.laborlaw.ragkbdemo.contract.web.ContractReviewController;
import com.laborlaw.ragkbdemo.contract.web.ContractReviewExceptionHandler;
import com.laborlaw.ragkbdemo.entity.KbChunkRef;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbLegacyImportLink;
import com.laborlaw.ragkbdemo.entity.KnowledgeDocument;
import com.laborlaw.ragkbdemo.entity.LegalDocument;
import com.laborlaw.ragkbdemo.mapper.KbChunkRefMapper;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import com.laborlaw.ragkbdemo.mapper.KnowledgeDocumentMapper;
import com.laborlaw.ragkbdemo.mapper.LegalDocumentMapper;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationGateway;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationRequest;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.EmbeddingGateway;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
import com.laborlaw.ragkbdemo.service.EsIndexService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ContractReviewIntegrationTest {
    private static final String PROBATION_TITLE = "中华人民共和国劳动合同法";
    private static final String PROBATION_TEXT =
            "第十九条 劳动合同期限三个月以上不满一年的，试用期不得超过一个月；"
                    + "劳动合同期限一年以上不满三年的，试用期不得超过二个月；"
                    + "三年以上固定期限和无固定期限的劳动合同，试用期不得超过六个月。";

    private static final String INTERPRETATION_TITLE =
            "最高人民法院关于审理劳动争议案件适用法律问题的解释（一）";
    private static final String ART32_P1 =
            "用人单位与其招用的已经依法享受养老保险待遇或者领取退休金的人员发生用工争议而提起诉讼的，人民法院应当按劳务关系处理。";
    private static final String ART32_P2 =
            "企业停薪留职人员、未达到法定退休年龄的内退人员、下岗待岗人员以及企业经营性停产放长假人员，因与新的用人单位发生用工争议而提起诉讼的，人民法院应当按劳动关系处理。";
    private static final String ART32_TEXT = "第三十二条 " + ART32_P1 + " 【编注】 " + ART32_P2;

    @Configuration
    @EnableConfigurationProperties({ContractReviewProperties.class, RagAiProperties.class})
    @Import({
            ContractReviewConfiguration.class,
            DefaultContractReviewPipeline.class,
            ContractReviewController.class,
            ContractReviewExceptionHandler.class,
            PublicIssueSerializer.class
    })
    static class TestSlice { }

    private HttpServer esServer;

    @AfterEach
    void stopEs() {
        if (esServer != null) {
            esServer.stop(0);
            esServer = null;
        }
    }

    private ApplicationContextRunner baseRunner(
            EmbeddingGateway embedding,
            ChatGenerationGateway generation,
            KnowledgeDocumentMapper docs,
            KbDocumentVersionMapper versions,
            KbChunkRefMapper chunks,
            KbLegacyImportLinkMapper links,
            LegalDocumentMapper sources,
            EsIndexService splitter) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withUserConfiguration(TestSlice.class)
                .withBean(QuestionRedactor.class, QuestionRedactor::new)
                .withBean(EmbeddingGateway.class, () -> embedding)
                .withBean(ChatGenerationGateway.class, () -> generation)
                .withBean(KnowledgeDocumentMapper.class, () -> docs)
                .withBean(KbDocumentVersionMapper.class, () -> versions)
                .withBean(KbChunkRefMapper.class, () -> chunks)
                .withBean(KbLegacyImportLinkMapper.class, () -> links)
                .withBean(LegalDocumentMapper.class, () -> sources)
                .withBean(EsIndexService.class, () -> splitter);
    }

    private static MockMvc mockMvc(org.springframework.context.ApplicationContext context) {
        ObjectMapper mapper = context.getBean(ObjectMapper.class);
        return MockMvcBuilders.standaloneSetup(context.getBean(ContractReviewController.class))
                .setControllerAdvice(context.getBean(ContractReviewExceptionHandler.class))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void disabledByDefaultHasNoPipelineBeansAndReturns404WithZeroCalls() {
        var embedding = mock(EmbeddingGateway.class);
        var generation = mock(ChatGenerationGateway.class);
        var docs = mock(KnowledgeDocumentMapper.class);
        var versions = mock(KbDocumentVersionMapper.class);
        var chunks = mock(KbChunkRefMapper.class);
        var links = mock(KbLegacyImportLinkMapper.class);
        var sources = mock(LegalDocumentMapper.class);
        var splitter = mock(EsIndexService.class);

        baseRunner(embedding, generation, docs, versions, chunks, links, sources, splitter)
                .withPropertyValues("rag.ai.elasticsearch.knowledge-index=legal_knowledge_index_v1")
                .run(context -> {
                    assertThat(context).hasNotFailed()
                            .hasSingleBean(ContractReviewController.class)
                            .hasSingleBean(ContractReviewExceptionHandler.class)
                            .hasSingleBean(ContractReviewProperties.class)
                            .hasSingleBean(PublicIssueSerializer.class)
                            .doesNotHaveBean(ContractReviewPipeline.class)
                            .doesNotHaveBean(ContractPrivacyGuard.class)
                            .doesNotHaveBean(ClauseExtractor.class)
                            .doesNotHaveBean(ContractRetrieval.class)
                            .doesNotHaveBean(ContractRiskReviewer.class)
                            .doesNotHaveBean(LegalValidityChecker.class)
                            .doesNotHaveBean(ContractComplianceAuditor.class);

                    MockMvc mvc = mockMvc(context);
                    mvc.perform(post("/api/contracts/review")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("""
                                            {"clientRequestId":"req-off-1","scope":"EXCERPT","text":"合同期限2年，试用期6个月。"}
                                            """))
                            .andExpect(status().isNotFound())
                            .andExpect(jsonPath("$.code").value(404))
                            .andExpect(jsonPath("$.data.errorCode").value("DISABLED"));
                });

        verifyNoInteractions(embedding, generation, docs, versions, chunks, links, sources, splitter);
    }

    @Test
    void enabledWithV1IndexFailsStartupStrictlyWithoutFallback() {
        baseRunner(
                mock(EmbeddingGateway.class),
                mock(ChatGenerationGateway.class),
                mock(KnowledgeDocumentMapper.class),
                mock(KbDocumentVersionMapper.class),
                mock(KbChunkRefMapper.class),
                mock(KbLegacyImportLinkMapper.class),
                mock(LegalDocumentMapper.class),
                mock(EsIndexService.class))
                .withPropertyValues(
                        "rag.contract-review.enabled=true",
                        "rag.ai.elasticsearch.knowledge-index=legal_knowledge_index_v1")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(ContractReviewErrorCode.Failure.class);
                    Throwable root = context.getStartupFailure();
                    while (root.getCause() != null) {
                        root = root.getCause();
                    }
                    assertThat(((ContractReviewErrorCode.Failure) root).code())
                            .isEqualTo(ContractReviewErrorCode.INDEX_MISMATCH);
                });
    }

    @Test
    void enabledWithV2IndexRunsEndToEndWithRedactionNullUnverifiedLevelAndRepealGate() throws Exception {
        String esJson = """
                {
                  "responses": [
                    {"hits": {"hits": [%s]}},
                    {"hits": {"hits": [%s]}}
                  ]
                }
                """.formatted(probationHitJson(), probationHitJson());
        esServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        esServer.createContext("/", exchange -> {
            try (exchange) {
                byte[] bytes = esJson.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        esServer.start();
        String esUrl = "http://127.0.0.1:" + esServer.getAddress().getPort();

        EmbeddingGateway embedding = new EmbeddingGateway() {
            @Override
            public int expectedDimension() { return 2048; }
            @Override
            public List<Double> embed(String question) { return Collections.nCopies(2048, 0.1); }
            @Override
            public List<Double> embed(String question, RequestBudget budget) { return Collections.nCopies(2048, 0.1); }
        };

        List<String> capturedPrompts = new ArrayList<>();
        ChatGenerationGateway generation = new ChatGenerationGateway() {
            @Override
            public ChatGenerationResponse generate(ChatGenerationRequest request) {
                throw new AssertionError("budget overload required");
            }
            @Override
            public ChatGenerationResponse generate(ChatGenerationRequest request, RequestBudget budget) {
                capturedPrompts.add(request.question());
                int citationNo = 1;
                if (!request.contextBlocks().isEmpty()) {
                    String first = request.contextBlocks().get(0);
                    int open = first.indexOf('[');
                    int close = first.indexOf(']');
                    if (open == 0 && close > 1) {
                        citationNo = Integer.parseInt(first.substring(1, close));
                    }
                }
                return new ChatGenerationResponse("""
                        {"level":"HIGH","citationNos":[%d]}
                        """.formatted(citationNo), "mock", "stop", 10, 10);
            }
        };

        ObjectMapper plainMapper = new ObjectMapper();
        EsIndexService splitter = new EsIndexService(new RagAiProperties(), plainMapper);

        KnowledgeDocumentMapper docs = mock(KnowledgeDocumentMapper.class);
        KbDocumentVersionMapper versions = mock(KbDocumentVersionMapper.class);
        KbChunkRefMapper chunks = mock(KbChunkRefMapper.class);
        KbLegacyImportLinkMapper links = mock(KbLegacyImportLinkMapper.class);
        LegalDocumentMapper sources = mock(LegalDocumentMapper.class);
        stubLegalCorpus(splitter, docs, versions, chunks, links, sources);

        baseRunner(embedding, generation, docs, versions, chunks, links, sources, splitter)
                .withPropertyValues(
                        "rag.contract-review.enabled=true",
                        "rag.ai.elasticsearch.url=" + esUrl,
                        "rag.ai.elasticsearch.knowledge-index=legal_knowledge_index_v2")
                .run(context -> {
                    assertThat(context).hasNotFailed()
                            .hasSingleBean(ContractReviewPipeline.class)
                            .hasSingleBean(ContractPrivacyGuard.class)
                            .hasSingleBean(ClauseExtractor.class)
                            .hasSingleBean(ContractRetrieval.class)
                            .hasSingleBean(ContractRiskReviewer.class)
                            .hasSingleBean(LegalValidityChecker.class)
                            .hasSingleBean(ContractComplianceAuditor.class);

                    // Verify paragraph-level repeal gate through the wired LegalValidityChecker bean
                    LegalValidityChecker checker = context.getBean(LegalValidityChecker.class);
                    LocalDate afterRepeal = LocalDate.of(2026, 12, 27);
                    var p1 = new ContractReviewCitation(1, INTERPRETATION_TITLE, "解释（一）第32条第1款",
                            "第三十二条", 1, ART32_P1, 20L, LocalDate.of(2021, 1, 1), 0.9);
                    var p2 = new ContractReviewCitation(2, INTERPRETATION_TITLE, "解释（一）第32条第2款",
                            "第三十二条", 2, ART32_P2, 20L, LocalDate.of(2021, 1, 1), 0.9);
                    assertThat(checker.check(p1, afterRepeal, Checkpoint.BEFORE_MODEL)).isEqualTo(Verdict.REPEALED);
                    assertThat(checker.check(p1, afterRepeal, Checkpoint.BEFORE_PUBLICATION)).isEqualTo(Verdict.REPEALED);
                    assertThat(checker.check(p2, afterRepeal, Checkpoint.BEFORE_MODEL)).isEqualTo(Verdict.VALID);
                    assertThat(checker.check(p2, afterRepeal, Checkpoint.BEFORE_PUBLICATION)).isEqualTo(Verdict.VALID);

                    // Run real MockMvc HTTP request through the full wired 3-agent pipeline + Jackson serializer
                    String requestBody = """
                            {
                              "clientRequestId": "req-e2e-1",
                              "scope": "EXCERPT",
                              "text": "手机13800138000，身份证110101199001011234。\\n合同期限两年，试用期为六个月。\\n试用期工资为正式工资的70%。月薪8000元。"
                            }
                            """;
                    MockMvc mvc = mockMvc(context);
                    String responseJson = mvc.perform(post("/api/contracts/review")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(requestBody))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString(StandardCharsets.UTF_8);

                    // Raw sensitive inputs must never leak into prompts or public HTTP response
                    for (String secret : List.of("13800138000", "110101199001011234", "8000")) {
                        assertThat(responseJson).doesNotContain(secret);
                        for (String prompt : capturedPrompts) {
                            assertThat(prompt).doesNotContain(secret);
                        }
                    }

                    JsonNode root = context.getBean(ObjectMapper.class).readTree(responseJson);
                    JsonNode report = root.path("data");
                    assertThat(report.path("status").asText())
                            .withFailMessage("Unexpected response: %s", responseJson)
                            .isEqualTo("PARTIAL");

                    JsonNode issues = report.path("issues");
                    assertThat(issues.isArray()).isTrue();
                    boolean sawVerifiedHigh = false;
                    boolean sawUnverifiedNullLevel = false;
                    for (JsonNode issue : issues) {
                        String vs = issue.path("verificationStatus").asText();
                        if ("VERIFIED".equals(vs) && "HIGH".equals(issue.path("level").asText())) {
                            sawVerifiedHigh = true;
                        }
                        if ("UNVERIFIED".equals(vs)) {
                            assertThat(issue.has("level")).isTrue();
                            assertThat(issue.get("level").isNull()).isTrue();
                            sawUnverifiedNullLevel = true;
                        }
                    }
                    assertThat(sawVerifiedHigh).isTrue();
                    assertThat(sawUnverifiedNullLevel).isTrue();
                });
    }

    private static String probationHitJson() {
        return """
                {"_index":"legal_knowledge_index_v2","_score":0.95,"_source":{
                  "document_status":"PUBLISHED",
                  "jurisdiction_code":"CN",
                  "source_title":"%s",
                  "source_label":"劳动合同法第19条",
                  "article_no":"第十九条",
                  "content":"%s",
                  "authority_level":1,
                  "chunk_ref_id":19,
                  "document_version_id":10,
                  "effective_from":"2013-07-01"
                }}
                """.formatted(PROBATION_TITLE, PROBATION_TEXT);
    }

    private static void stubLegalCorpus(
            EsIndexService splitter,
            KnowledgeDocumentMapper docs,
            KbDocumentVersionMapper versions,
            KbChunkRefMapper chunks,
            KbLegacyImportLinkMapper links,
            LegalDocumentMapper sources) {
        KnowledgeDocument probationDoc = doc(1L, 10L, PROBATION_TITLE);
        KnowledgeDocument interpDoc = doc(2L, 20L, INTERPRETATION_TITLE);
        KbDocumentVersion probationVer = version(10L, 1L, LocalDate.of(2013, 7, 1), PROBATION_TEXT);
        KbDocumentVersion interpVer = version(20L, 2L, LocalDate.of(2021, 1, 1), ART32_TEXT);
        KbLegacyImportLink probationLink = link(1L, 100L);
        KbLegacyImportLink interpLink = link(2L, 200L);
        LegalDocument probationSrc = source(100L, PROBATION_TITLE, "local-json:labor-contract-law", PROBATION_TEXT);
        LegalDocument interpSrc = source(200L, "劳动争议司法解释资料一", "local-json:labor-dispute-interpretation-1", ART32_TEXT);
        KbChunkRef probationChunk = chunkRef(splitter, 10L, "第十九条", PROBATION_TEXT);
        KbChunkRef interpChunk = chunkRef(splitter, 20L, "第三十二条", ART32_TEXT);

        when(versions.selectByIds(anyCollection())).thenAnswer(inv -> {
            List<KbDocumentVersion> out = new ArrayList<>();
            for (Object id : inv.<java.util.Collection<?>>getArgument(0)) {
                if (Long.valueOf(10L).equals(id)) out.add(probationVer);
                if (Long.valueOf(20L).equals(id)) out.add(interpVer);
            }
            return out;
        });
        when(docs.selectByIds(anyCollection())).thenAnswer(inv -> {
            List<KnowledgeDocument> out = new ArrayList<>();
            for (Object id : inv.<java.util.Collection<?>>getArgument(0)) {
                if (Long.valueOf(1L).equals(id)) out.add(probationDoc);
                if (Long.valueOf(2L).equals(id)) out.add(interpDoc);
            }
            return out;
        });
        when(links.selectList(any())).thenReturn(List.of(probationLink, interpLink));
        when(sources.selectByIds(anyCollection())).thenAnswer(inv -> {
            List<LegalDocument> out = new ArrayList<>();
            for (Object id : inv.<java.util.Collection<?>>getArgument(0)) {
                if (Long.valueOf(100L).equals(id)) out.add(probationSrc);
                if (Long.valueOf(200L).equals(id)) out.add(interpSrc);
            }
            return out;
        });
        when(chunks.selectList(any())).thenReturn(List.of(probationChunk, interpChunk));
    }

    private static KnowledgeDocument doc(long id, long versionId, String title) {
        KnowledgeDocument d = new KnowledgeDocument();
        d.setId(id);
        d.setCurrentVersionId(versionId);
        d.setTitle(title);
        d.setJurisdictionCode("CN");
        d.setStatus("PUBLISHED");
        return d;
    }

    private static KbDocumentVersion version(long id, long docId, LocalDate effectiveDate, String rawText) {
        KbDocumentVersion v = new KbDocumentVersion();
        v.setId(id);
        v.setDocumentId(docId);
        v.setEffectiveDate(effectiveDate);
        v.setReviewStatus("APPROVED");
        v.setValidityStatus("EFFECTIVE");
        v.setContentSha256(sha256(rawText));
        return v;
    }

    private static KbLegacyImportLink link(long docId, long legacyId) {
        KbLegacyImportLink l = new KbLegacyImportLink();
        l.setDocumentId(docId);
        l.setLegacyDocumentId(legacyId);
        return l;
    }

    private static LegalDocument source(long id, String title, String groupCode, String rawText) {
        LegalDocument s = new LegalDocument();
        s.setId(id);
        s.setSourceTitle(title);
        s.setGroupCode(groupCode);
        s.setRawText(rawText);
        return s;
    }

    private static KbChunkRef chunkRef(EsIndexService splitter, long versionId, String articleNo, String rawText) {
        var split = splitter.splitLegalDocument(rawText).get(0);
        KbChunkRef c = new KbChunkRef();
        c.setDocumentVersionId(versionId);
        c.setChunkNo(split.chunkIndex());
        c.setArticleNo(articleNo);
        c.setStatus("ACTIVE");
        c.setContentSha256(sha256(split.content()));
        return c;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
