package com.laborlaw.ragkbdemo.contract.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractor;
import com.laborlaw.ragkbdemo.contract.api.ContractComplianceAuditor;
import com.laborlaw.ragkbdemo.contract.api.ContractPrivacyGuard;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewPipeline;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.RedactedContractInput;
import com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties;
import com.laborlaw.ragkbdemo.contract.pipeline.DefaultContractReviewPipeline;
import com.laborlaw.ragkbdemo.controller.GlobalExceptionHandler;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode.*;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.EXCERPT;
import static com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties.MAX_BODY_BYTES;
import static com.laborlaw.ragkbdemo.contract.config.ContractReviewProperties.MAX_TEXT_CODE_POINTS;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = ContractReviewController.class, properties = {
        "rag.contract-review.enabled=true",
        "logging.level.org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver=DEBUG"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(ContractReviewProperties.class)
@ExtendWith(OutputCaptureExtension.class)
class ContractReviewControllerTest {
    private static final String URL = "/api/contracts/review";
    private static final String SECRET = "RAW_SENTINEL 月薪98765 110101209912319999";
    private static final String DRAFT = "DRAFT_SENTINEL";
    private static final String VALID = "{\"clientRequestId\":\"id\",\"text\":\"" + SECRET + "\"}";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired ContractReviewProperties properties;
    @Autowired GlobalExceptionHandler global;
    @MockitoBean ContractReviewPipeline pipeline;
    @MockitoBean ContractPrivacyGuard privacy;
    @MockitoBean ClauseExtractor extractor;
    @MockitoBean ContractRiskReviewer reviewer;
    @MockitoBean ContractComplianceAuditor auditor;
    @MockitoBean LegalValidityChecker checker;
    @MockitoBean AdminAccessInterceptor adminAccess;
    @MockitoBean AdminAuditInterceptor adminAudit;

    @BeforeEach
    void enable() {
        properties.setEnabled(true);
        properties.setAuditBudget(Duration.ofSeconds(20));
        properties.setMaxBodyBytes(MAX_BODY_BYTES);
        properties.setMaxTextCodePoints(MAX_TEXT_CODE_POINTS);
        var real = new DefaultContractReviewPipeline(properties, privacy, extractor, reviewer, auditor, checker);
        when(pipeline.review(any())).thenAnswer(call -> real.review(call.getArgument(0)));
    }

    @Test
    void disabledDoesNotReadEvenInvalidOrOversizedBodiesOrInvokeThePipeline() throws Exception {
        properties.setEnabled(false);
        expectError(json(VALID), DISABLED);
        expectError(json("{"), DISABLED);
        expectError(json(" ".repeat(MAX_BODY_BYTES + 1)), DISABLED);
        expectError(context -> new MockHttpServletRequest(context, "POST", URL) {
            @Override public ServletInputStream getInputStream() {
                throw new AssertionError("disabled endpoint attempted to read body");
            }
        }, DISABLED);
        verifyNoInteractions(pipeline, privacy, extractor, reviewer, auditor, checker);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "null", "[]", "{", "{}",
            "{\"clientRequestId\":\"id\",\"text\":\"　 \\n\"}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\",\"jurisdictionCode\":\"US\"}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\",\"scope\":0}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\",\"scope\":null}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\",\"text\":\"y\"}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\",\"index\":\"other\"}",
            "{\"clientRequestId\":\"id\",\"text\":\"x\"} {}"})
    void rejectsInvalidJsonAndFieldsBeforeCallingThePipeline(String body) throws Exception {
        expectError(json(body), INVALID_REQUEST);
        verifyNoInteractions(pipeline);
    }

    @Test
    void rejectsNonJsonQueryAndInvalidUtf8() throws Exception {
        expectError(post(URL).content(VALID), INVALID_REQUEST);
        expectError(post(URL).contentType("text/plain").content(VALID), INVALID_REQUEST);
        expectError(post(URL).contentType("application/json;charset=UTF-16").content(VALID), INVALID_REQUEST);
        expectError(json(VALID).queryParam("scope", "FULL"), INVALID_REQUEST);
        byte[] bytes = VALID.getBytes(UTF_8);
        bytes[bytes.length - 3] = (byte) 0xff;
        expectError(post(URL).contentType(APPLICATION_JSON).content(bytes), INVALID_REQUEST);
        expectError(json(VALID.replace(SECRET, "\\uD800")), INVALID_REQUEST);
        verifyNoInteractions(pipeline);
    }

    @Test
    void actualBytesWinOverMissingLengthAndPrecedeJsonBinding() throws Exception {
        String padded = VALID + " ".repeat(MAX_BODY_BYTES - VALID.getBytes(UTF_8).length);
        doThrow(PRIVACY_BLOCKED.failure()).when(pipeline).review(any());
        expectError(json(padded), PRIVACY_BLOCKED);
        expectError(context -> {
            var http = new MockHttpServletRequest(context, "POST", URL) {
                @Override public int getContentLength() { return -1; }
                @Override public long getContentLengthLong() { return -1; }
            };
            http.setContentType(APPLICATION_JSON.toString());
            http.setContent((padded + "!").getBytes(UTF_8));
            return http;
        }, BODY_TOO_LARGE);
        verify(pipeline, times(1)).review(any());
    }

    @Test
    void countsSupplementaryCharactersOnceAndPreservesWhitespaceAndDefaults() throws Exception {
        String text = " " + "𠮷".repeat(MAX_TEXT_CODE_POINTS - 2) + " ";
        doThrow(PRIVACY_BLOCKED.failure()).when(pipeline).review(any());
        expectError(json(VALID.replace(SECRET, text)), PRIVACY_BLOCKED);
        expectError(json(VALID.replace(SECRET, text + "𠮷")), TEXT_TOO_LONG);
        verify(pipeline).review(new ContractReviewRequest("id", text, EXCERPT, "CN"));
        verifyNoMoreInteractions(pipeline);
    }

    @Test
    void respectsTighterConfiguredLimits() throws Exception {
        properties.setMaxBodyBytes(VALID.getBytes(UTF_8).length);
        properties.setMaxTextCodePoints(1);
        expectError(json(VALID + " "), BODY_TOO_LARGE);
        expectError(json(VALID), TEXT_TOO_LONG);
        verifyNoInteractions(pipeline);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pass", "partial", "insufficient"})
    void successUsesTheFrozenEnvelopeAndNoStore(String sample) throws Exception {
        try (var in = getClass().getResourceAsStream("/contract/fixtures/sample-report-" + sample + ".json")) {
            var fixture = (ObjectNode) mapper.readTree(in);
            prepareDraft();
            when(auditor.audit(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
                fixture.put("reviewId", call.getArgument(0, String.class));
                fixture.put("asOfDate", call.getArgument(1, LocalDate.class).toString());
                return mapper.treeToValue(fixture, ContractReviewReport.class);
            });
            String body = mvc.perform(json(VALID)).andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                    .andReturn().getResponse().getContentAsString(UTF_8);
            var expected = mapper.createObjectNode().put("code", 0).put("message", "success");
            // PublicIssueSerializer (@JsonComponent) suppresses placeholder level on UNVERIFIED issues.
            for (var issue : fixture.path("issues")) {
                if ("UNVERIFIED".equals(issue.path("verificationStatus").asText())) {
                    ((ObjectNode) issue).putNull("level");
                }
            }
            expected.set("data", fixture);
            assertThat(mapper.readTree(body)).isEqualTo(expected);
            assertThat(body).doesNotContain(SECRET, DRAFT);
        }
    }

    @Test
    void privacyBlockShortCircuitsAgents() throws Exception {
        when(privacy.redact(any())).thenThrow(PRIVACY_BLOCKED.failure());
        expectError(json(VALID), PRIVACY_BLOCKED);
        verify(privacy).redact(new ContractReviewRequest("id", SECRET, EXCERPT, "CN"));
        verifyNoInteractions(extractor, reviewer, auditor, checker);
    }

    @ParameterizedTest
    @EnumSource(value = ContractReviewErrorCode.class, names = {"INDEX_MISMATCH", "SERVICE_UNAVAILABLE", "BUDGET_EXCEEDED"})
    void mapsTypedFailuresWithoutPublishingADraft(ContractReviewErrorCode code) throws Exception {
        prepareDraft();
        when(auditor.audit(any(), any(), any(), any(), any(), any())).thenThrow(code.failure());
        expectError(json(VALID), code);
        verify(auditor).audit(any(), any(), any(), any(), same(checker), any());
    }

    @Test
    void asyncAgentFailuresPreserveOnlyThePublicCode(CapturedOutput output) throws Exception {
        prepareDraft();
        when(auditor.audit(any(), any(), any(), any(), any(), any()))
                .thenThrow(new CompletionException(SECRET, new TimeoutException(DRAFT)))
                .thenThrow(new CompletionException(DRAFT, INDEX_MISMATCH.failure()));
        expectError(json(VALID), BUDGET_EXCEEDED);
        expectError(json(VALID), INDEX_MISMATCH);
        assertThat(output.getAll()).doesNotContain("RAW_SENTINEL", "98765", "110101209912319999", DRAFT);
    }

    @Test
    void hardAuditTimeoutCancelsTheWorkerAndNeverPublishesADraft() throws Exception {
        properties.setAuditBudget(Duration.ofMillis(250));
        prepareDraft();
        var interrupted = new CountDownLatch(1);
        when(auditor.audit(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return null;
        });
        expectError(json(VALID), BUDGET_EXCEEDED);
        assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void parserProviderAndAuditSecretsNeverReachMvcExceptionsResponsesOrLogs(CapturedOutput output) throws Exception {
        assertThat(global).isNotNull();
        expectError(json(VALID.substring(0, VALID.length() - 2)), INVALID_REQUEST);
        prepareDraft();
        when(auditor.audit(any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException(DRAFT, new RuntimeException(SECRET)));
        expectError(json(VALID), INTERNAL_ERROR);
        doThrow(new IllegalArgumentException(SECRET)).when(pipeline).review(any());
        expectError(json(VALID), INTERNAL_ERROR);
        assertThat(output.getAll()).doesNotContain("RAW_SENTINEL", "98765", "110101209912319999", DRAFT);
    }

    private void prepareDraft() {
        var input = new RedactedContractInput("脱敏", EXCERPT, List.of(new RedactedContractInput.Paragraph(0, 0, 2)),
                new RedactedContractInput.LocalFacts(null, null, null, null, null, null),
                new RedactedContractInput.PrivacyAudit(1, true));
        var issue = new ContractReviewIssue("i1", "c1", "TEST", ContractReviewIssue.Level.HIGH,
                ContractReviewIssue.VerificationStatus.VERIFIED, DRAFT, List.of(1), DRAFT, null);
        when(privacy.redact(any())).thenReturn(input);
        when(extractor.extract(any(), any())).thenReturn(new ClauseExtractionResult(List.of(), List.of(), List.of(), EXCERPT, 1));
        when(reviewer.review(any(), any(), any(), any(), any()))
                .thenReturn(new ContractRiskReviewer.Result(List.of(issue), List.of(), List.of(), 1));
    }

    private static MockHttpServletRequestBuilder json(String body) {
        return post(URL).contentType(APPLICATION_JSON).content(body.getBytes(UTF_8));
    }

    private void expectError(RequestBuilder request, ContractReviewErrorCode code) throws Exception {
        var result = mvc.perform(request).andExpect(status().is(code.httpStatus().value()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(code.httpStatus().value()))
                .andExpect(jsonPath("$.message").value(code.message()))
                .andExpect(jsonPath("$.data.errorCode").value(code.name())).andReturn();
        assertThat(result.getResolvedException()).isInstanceOf(Failure.class).hasMessage(code.message())
                .hasNoCause().hasNoSuppressedExceptions();
        String body = result.getResponse().getContentAsString(UTF_8);
        assertThat(body).doesNotContain("RAW_SENTINEL", "98765", "110101209912319999", DRAFT);
        assertThat(mapper.readTree(body).get("data").size()).isOne();
    }
}
