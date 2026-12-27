package com.laborlaw.ragkbdemo.contract.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.RagAiProperties;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint;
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
import com.laborlaw.ragkbdemo.service.EsIndexService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint.BEFORE_MODEL;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint.BEFORE_PUBLICATION;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class ParagraphValidityCheckerTest {
    private static final LocalDate DATE = LocalDate.of(2025, 9, 1);
    private static final LocalDate FROM = LocalDate.of(2021, 1, 1);
    private static final String TITLE = "最高人民法院关于审理劳动争议案件适用法律问题的解释（一）";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final EsIndexService SPLITTER = new EsIndexService(new RagAiProperties(), JSON);

    private final KnowledgeDocumentMapper documents = mock(KnowledgeDocumentMapper.class);
    private final KbDocumentVersionMapper versions = mock(KbDocumentVersionMapper.class);
    private final KbChunkRefMapper chunks = mock(KbChunkRefMapper.class);
    private final KbLegacyImportLinkMapper links = mock(KbLegacyImportLinkMapper.class);
    private final LegalDocumentMapper sources = mock(LegalDocumentMapper.class);
    private final ParagraphValidityChecker checker =
            new ParagraphValidityChecker(documents, versions, chunks, links, sources, SPLITTER);

    private final KbDocumentVersion version = new KbDocumentVersion();
    private final KnowledgeDocument document = new KnowledgeDocument();
    private final LegalDocument original = new LegalDocument();
    private final KbChunkRef chunk = new KbChunkRef();
    private String first;
    private String second;
    private String mixed;

    @BeforeEach
    void importedVersion() throws IOException {
        String fullText = article("explanation1", 32);
        mixed = fullText.substring(fullText.indexOf(' ') + 1);
        first = mixed.substring(0, mixed.indexOf('【'));
        second = mixed.substring(mixed.indexOf('】') + 1).strip();
        document.setId(15L);
        document.setJurisdictionCode("CN");
        document.setCurrentVersionId(18L);
        document.setStatus("PUBLISHED");
        version.setId(18L);
        version.setDocumentId(15L);
        version.setEffectiveDate(FROM);
        version.setReviewStatus("APPROVED");
        version.setValidityStatus("EFFECTIVE");
        KbLegacyImportLink link = new KbLegacyImportLink();
        link.setDocumentId(15L);
        link.setLegacyDocumentId(16L);
        original.setId(16L);
        chunk.setDocumentVersionId(18L);
        chunk.setChunkNo(0);
        chunk.setStatus("ACTIVE");
        load("劳动争议司法解释资料一", "local-json:labor-dispute-interpretation-1", fullText, "第三十二条");
        when(documents.selectByIds(anyCollection())).thenReturn(List.of(document));
        when(versions.selectByIds(anyCollection())).thenReturn(List.of(version));
        when(chunks.selectList(any())).thenReturn(List.of(chunk));
        when(links.selectList(any())).thenReturn(List.of(link));
        when(sources.selectByIds(anyCollection())).thenReturn(List.of(original));
    }

    private static String article(String file, int number) throws IOException {
        var data = JSON.readTree(Path.of("..", "request", "data", file + ".json").toFile());
        return data.get(number - 1).path("full_text").asText();
    }

    private static String importedText(String file) throws IOException {
        var data = JSON.readTree(Path.of("..", "request", "data", file + ".json").toFile());
        List<String> articles = new ArrayList<>();
        data.forEach(row -> articles.add(row.path("full_text").asText().trim()));
        return String.join("\n\n", articles);
    }

    private void load(String title, String group, String fullText, String article) {
        document.setTitle(title);
        original.setSourceTitle(title);
        original.setGroupCode(group);
        original.setRawText(fullText);
        version.setContentSha256(digest(fullText));
        chunk.setArticleNo(article);
        chunk.setContentSha256(digest(fullText));
    }

    @ParameterizedTest
    @EnumSource(Checkpoint.class)
    void repealIsDateParagraphAndSourceSpecific(Checkpoint checkpoint) throws IOException {
        var old = citation(TITLE, "第三十二条", 1, first);
        assertThat(checker.check(old, DATE.minusDays(1), checkpoint)).isEqualTo(VALID);
        assertThat(checker.check(citation(TITLE, "32", null, "本条第一款自2025年9月1日起废止"),
                DATE.minusDays(1), checkpoint)).isEqualTo(AMBIGUOUS);
        assertThat(checker.check(old, DATE, checkpoint)).isEqualTo(REPEALED);
        assertThat(checker.check(citation("劳动争议司法解释资料一", "第32条", 1, "应当按劳务关系处理。"),
                DATE.plusDays(90), checkpoint)).isEqualTo(REPEALED);
        assertThat(checker.check(citation("劳动争议司法解释(一)", "３２", 2, second), DATE, checkpoint))
                .isEqualTo(VALID);
        assertThat(checker.check(citation(TITLE, "第32条", 2, "人民法院应当按劳动关系处理。"),
                DATE, checkpoint)).isEqualTo(VALID);
        assertThat(checker.check(citation(TITLE, "第三十二条", null, mixed), DATE, checkpoint)).isEqualTo(AMBIGUOUS);
        assertThat(checker.check(citation(TITLE, "第三十二条", null, second), DATE, checkpoint)).isEqualTo(AMBIGUOUS);
        for (String suspect : List.of(first, mixed, "人民法院应当按", "本条第一款自2025年9月1日起废止")) {
            assertThat(checker.check(citation(TITLE, "第三十二条", 2, suspect), DATE, checkpoint)).isEqualTo(AMBIGUOUS);
        }
        assertThat(checker.check(citation(TITLE, "第三十二条", 1, second), DATE, checkpoint)).isEqualTo(AMBIGUOUS);
        assertThat(checker.check(citation(TITLE, "第三十二条", 2, "伪造的法律片段"), DATE, checkpoint)).isEqualTo(UNKNOWN);

        String other = article("explanation1", 33);
        load(TITLE, "local-json:labor-dispute-interpretation-1", other, "第三十三条");
        assertThat(checker.check(citation(TITLE, "第33条", 1, "未依法取得就业证件"), DATE, checkpoint)).isEqualTo(VALID);
        load("中华人民共和国劳动合同法", "local-json:labor-contract-law", article("LaborContractLaw", 32), "第32条");
        assertThat(checker.check(citation("劳动合同法", "第三十二条", 1, "强令冒险作业"), DATE, checkpoint)).isEqualTo(VALID);
    }

    @Test
    void batchUsesOneReadPerTableAndPublicationTakesANewSnapshot() {
        var old = citation(TITLE, "32", 1, first);
        var live = citation(TITLE, "32", 2, second);
        var checked = checker.checkAll(List.of(old, live), DATE, BEFORE_MODEL);
        assertThat(checked).containsEntry(old, REPEALED).containsEntry(live, VALID);
        verify(documents).selectByIds(anyCollection());
        verify(versions).selectByIds(anyCollection());
        verify(chunks).selectList(any());
        verify(links).selectList(any());
        verify(sources).selectByIds(anyCollection());
        verifyNoMoreInteractions(documents, versions, chunks, links, sources);
        document.setCurrentVersionId(19L);
        assertThat(checker.check(live, DATE, BEFORE_PUBLICATION)).isEqualTo(UNKNOWN);
    }

    @Test
    void actualImportedArticlesAreIndependentlyRecheckedAfterOneChunkChanges() throws IOException {
        String raw = importedText("explanation1");
        original.setRawText(raw);
        version.setContentSha256(digest(raw));
        var refs = SPLITTER.splitLegalDocument(raw).stream().map(split -> {
            KbChunkRef ref = new KbChunkRef();
            ref.setDocumentVersionId(version.getId());
            ref.setChunkNo(split.chunkIndex());
            ref.setArticleNo(split.articleNo());
            ref.setStatus("ACTIVE");
            ref.setContentSha256(digest(split.content()));
            return ref;
        }).toList();
        when(chunks.selectList(any())).thenReturn(refs);
        var live = citation(TITLE, "第32条", 2, second);
        var other = new ContractReviewCitation(2, TITLE, "第三十三条", "33", 2, "可以认定为劳动关系。",
                18L, FROM, 0.7);
        assertThat(checker.checkAll(List.of(live, other), DATE, BEFORE_MODEL))
                .containsEntry(live, VALID).containsEntry(other, VALID);
        refs.stream().filter(ref -> "第三十二条".equals(ref.getArticleNo())).findFirst().orElseThrow()
                .setContentSha256(digest(second));

        var clause = new ContractClause("c1", "用工关系", ContractClause.Category.OTHER, 0, 0, 7,
                "认定劳动关系。", 1, null);
        var extraction = new ClauseExtractionResult(List.of(clause), List.of(), List.of(),
                ContractReviewRequest.Scope.FULL, 1);
        var issues = List.of(live, other).stream().map(c -> new ContractReviewIssue("draft", "c1",
                "LABOR_RELATION_" + c.citationNo(), ContractReviewIssue.Level.MEDIUM,
                ContractReviewIssue.VerificationStatus.VERIFIED, "草稿", List.of(c.citationNo()), "草稿", null)).toList();
        var review = new ContractRiskReviewer.Result(issues, List.of(live, other), List.of(), 2);
        var report = new DefaultContractComplianceAuditor().audit("r1", DATE, extraction, review, checker,
                RequestBudget.start(Duration.ofSeconds(5)));
        assertThat(report.status()).isEqualTo(ContractReviewReport.Status.PARTIAL);
        assertThat(report.reviewTrace().publicCitationNos()).containsExactly(1);
        assertThat(report.citations()).extracting(ContractReviewCitation::quote).containsExactly(other.quote());
        verify(chunks, times(2)).selectList(any());
        verify(versions, times(2)).selectByIds(anyCollection());
    }

    @Test
    void repealingProvisionItselfIsEffectiveAndCitableOnCutover() throws IOException {
        String title = "劳动争议司法解释资料二";
        String text = article("explanation2", 21);
        load(title, "local-json:labor-dispute-interpretation-2", text, "第二十一条");
        version.setEffectiveDate(DATE);
        var basis = new ContractReviewCitation(10, "解释（二）", "第二十一条", "第21条", 1,
                "第三十二条第一款同时废止。", version.getId(), DATE, 0.9);
        assertThat(checker.check(basis, DATE.minusDays(1), BEFORE_MODEL)).isEqualTo(NOT_YET_EFFECTIVE);
        assertThat(checker.check(basis, DATE, BEFORE_PUBLICATION)).isEqualTo(VALID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"document", "version", "approval", "jurisdiction", "chunk", "sourceHash", "chunkHash",
            "chunkVersion", "date", "article", "paragraph", "title", "source", "missing", "error"})
    void cannotPublishIfMetadataOrTextCannotBeConfirmed(String corrupt) {
        switch (corrupt) {
            case "document" -> document.setStatus("DRAFT");
            case "version" -> version.setValidityStatus("PENDING");
            case "approval" -> version.setReviewStatus("PENDING");
            case "jurisdiction" -> document.setJurisdictionCode("OTHER");
            case "chunk" -> chunk.setStatus("SUPERSEDED");
            case "sourceHash" -> original.setRawText(original.getRawText() + "变更");
            case "chunkHash" -> chunk.setContentSha256(digest(second));
            case "chunkVersion" -> chunk.setDocumentVersionId(84L);
            case "date" -> version.setEffectiveDate(FROM.minusDays(1));
            case "article" -> chunk.setArticleNo("第三十二条之一");
            case "paragraph" -> chunk.setParagraphNo("第一款");
            case "title" -> document.setTitle("劳动争议司法解释资料二");
            case "source" -> original.setGroupCode("local-json:labor-dispute-interpretation-2");
            case "missing" -> when(versions.selectByIds(anyCollection())).thenReturn(List.of());
            case "error" -> when(links.selectList(any())).thenThrow(new IllegalStateException("sensitive"));
        }
        assertThat(checker.check(citation(TITLE, "第32条", 2, second), DATE, BEFORE_PUBLICATION))
                .isIn(UNKNOWN, AMBIGUOUS);
    }

    @Test
    void checksInclusiveVersionDatesAndExplicitInvalidation() {
        var live = citation(TITLE, "32", 2, second);
        assertThat(checker.check(live, FROM.minusDays(1), BEFORE_MODEL)).isEqualTo(NOT_YET_EFFECTIVE);
        assertThat(checker.check(live, FROM, BEFORE_MODEL)).isEqualTo(VALID);
        version.setExpiryDate(DATE);
        assertThat(checker.check(live, DATE, BEFORE_MODEL)).isEqualTo(VALID);
        assertThat(checker.check(live, DATE.plusDays(1), BEFORE_MODEL)).isEqualTo(EXPIRED);
        version.setValidityStatus("REPEALED");
        assertThat(checker.check(live, DATE, BEFORE_MODEL)).isEqualTo(REPEALED);
    }

    @Test
    void ordinaryArticlesRequireExactContinuousTextAndCorrectParagraph() throws IOException {
        load("中华人民共和国劳动合同法", "local-json:labor-contract-law", article("LaborContractLaw", 19), "第十九条");
        String text = "试用期不得超过二个月";
        assertThat(checker.check(citation("劳动合同法", "19", 1, text), DATE, BEFORE_MODEL)).isEqualTo(VALID);
        assertThat(checker.check(citation("劳动合同法", "19", 2, text), DATE, BEFORE_MODEL)).isEqualTo(AMBIGUOUS);
        assertThat(checker.check(citation("劳动合同法", "19", 1, "六个月。 同一用人单位"), DATE, BEFORE_MODEL))
                .isEqualTo(AMBIGUOUS);
        assertThat(checker.check(citation("劳动合同法", "19", 1, "试用期不得超过五个月"), DATE, BEFORE_MODEL))
                .isEqualTo(UNKNOWN);
        assertThat(checker.check(citation("劳动法", "19", 1, text), DATE, BEFORE_MODEL)).isEqualTo(UNKNOWN);
    }

    private static ContractReviewCitation citation(String title, String article, Integer paragraph, String quote) {
        return new ContractReviewCitation(1, title, "法律依据", article, paragraph, quote, 18L, FROM, 0.8);
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }
}
