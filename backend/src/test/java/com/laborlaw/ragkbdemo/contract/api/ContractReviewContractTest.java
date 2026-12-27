package com.laborlaw.ragkbdemo.contract.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.laborlaw.ragkbdemo.vo.ApiResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.EXCERPT;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.FULL;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContractReviewContractTest {
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    private JsonNode fixture(String name) throws IOException {
        try (var in = getClass().getResourceAsStream("/contract/fixtures/sample-" + name + ".json")) {
            assertThat(in).as(name).isNotNull();
            return mapper.readTree(in);
        }
    }

    private JsonNode json(Object value) throws IOException {
        return mapper.readTree(mapper.writeValueAsBytes(value));
    }

    @Test
    void requestFixtureRoundTripsAndRedactionFreeExampleUsesUtf16Offsets() throws IOException {
        JsonNode input = fixture("request");
        var request = mapper.treeToValue(input, ContractReviewRequest.class);
        assertThat(json(request)).isEqualTo(input);
        var report = mapper.treeToValue(fixture("report-partial"), ContractReviewReport.class);
        for (var clause : report.clauses()) {
            assertThat(request.text().substring(clause.startOffset(), clause.endOffset()))
                    .isEqualTo(clause.redactedExcerpt());
        }
    }

    @Test
    void omissionDefaultsToCnExcerptAndSupplementaryCharactersCountOnce() throws IOException {
        String text = "𠮷".repeat(20_000);
        var request = mapper.treeToValue(json(Map.of("clientRequestId", "demo", "text", text)),
                ContractReviewRequest.class);
        assertThat(request.scope()).isEqualTo(EXCERPT);
        assertThat(request.jurisdictionCode()).isEqualTo("CN");
        request.checkTextLimit(20_000);
        assertThatThrownBy(() -> request.checkTextLimit(19_999))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                        ex -> assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.TEXT_TOO_LONG));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"scope\":0}", "{\"scope\":null}", "{\"scope\":\"INVALID\"}",
            "{\"jurisdictionCode\":\"US\"}", "{\"text\":\"　 \"}", "{\"text\":123}",
            "{\"clientRequestId\":\"\"}", "{\"asOfDate\":\"2020-01-01\"}"})
    void rejectsInvalidFieldsAndScalarCoercion(String patch) throws IOException {
        var input = (ObjectNode) fixture("request");
        input.setAll((ObjectNode) mapper.readTree(patch));
        assertThatThrownBy(() -> mapper.treeToValue(input, ContractReviewRequest.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void missingCandidatesAreOnlyAllowedForFullContracts() throws IOException {
        var input = (ObjectNode) fixture("request");
        assertThat(mapper.treeToValue(input.put("scope", "FULL"), ContractReviewRequest.class).scope()).isEqualTo(FULL);
        var missing = List.of(ContractClause.MandatoryKey.REMUNERATION);
        var extraction = new ClauseExtractionResult(List.of(), missing, List.of(), FULL, 20);
        assertThat(extraction.missingCandidates()).isEqualTo(missing);
        assertThatThrownBy(() -> new ClauseExtractionResult(List.of(), missing, List.of(), EXCERPT, 20))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"partial, PARTIAL", "pass, COMPLETED", "insufficient, INSUFFICIENT"})
    void reportFixturesRoundTripAsResponseData(String name, ContractReviewReport.Status status) throws IOException {
        var data = fixture("report-" + name);
        var report = mapper.treeToValue(data, ContractReviewReport.class);
        assertThat(report.status()).isEqualTo(status);
        var envelope = json(ApiResponse.success(report));
        assertThat(envelope.path("code").asInt()).isZero();
        assertThat(envelope.get("data")).isEqualTo(data);
        assertThat(mapper.treeToValue(envelope.get("data"), ContractReviewReport.class)).isEqualTo(report);
        assertThat(data.has("reviewTrace")).isFalse();
        assertThat(data.has("asOfDate")).isTrue();
        assertThat(data.path("review_trace").path("partial").booleanValue())
                .isEqualTo(status == ContractReviewReport.Status.PARTIAL);
        assertThat(report.reviewTrace().publicCitationNos()).isEqualTo(report.citations().stream()
                .map(ContractReviewCitation::citationNo).toList());
    }

    @Test
    void traceHasOnlyApprovedKeysAndClosedCodes() throws IOException {
        var trace = mapper.treeToValue(fixture("report-partial").get("review_trace"), ReviewTrace.class);
        var tree = json(trace);
        assertThat(tree.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "version", "partial", "stages", "public_citation_nos");
        assertThat(tree.get("version").intValue()).isOne();
        for (JsonNode stage : tree.get("stages")) {
            assertThat(stage.fieldNames()).toIterable().containsExactlyInAnyOrder(
                    "name", "status", "elapsed_ms", "input_count", "output_count", "reason_code");
        }
        assertThat(tree.toString()).doesNotContain("奖金", "试用期", "98765", "salary", "prompt", "text", "quote");
        ((ObjectNode) tree.at("/stages/1")).put("reason_code", "工资98765");
        assertThatThrownBy(() -> mapper.treeToValue(tree, ReviewTrace.class))
                .isInstanceOf(JsonProcessingException.class);
        assertThatThrownBy(() -> new ReviewTrace(2, true, trace.stages(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewTrace(true, trace.stages(), List.of(1, 3)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReviewTrace(true, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void localFactsAndFreeTextStayOutOfDiagnosticsAndFactsStayOffTheWire() throws IOException {
        String secret = "合成人名 月薪98765";
        var request = new ContractReviewRequest(secret, secret, EXCERPT, "CN");
        var facts = new RedactedContractInput.LocalFacts(24, false, 1, null,
                new BigDecimal("98765"), new BigDecimal("87654"));
        var input = new RedactedContractInput(secret, EXCERPT,
                List.of(new RedactedContractInput.Paragraph(0, 0, secret.length())), facts,
                new RedactedContractInput.PrivacyAudit(1, true));
        var clause = new ContractClause("c1", secret, ContractClause.Category.REMUNERATION,
                0, 0, secret.length(), secret, 0.92, ContractClause.MandatoryKey.REMUNERATION);
        var issue = new ContractReviewIssue("i1", "c1", "TEST", ContractReviewIssue.Level.HIGH,
                ContractReviewIssue.VerificationStatus.UNVERIFIED, secret, List.of(), secret,
                ReviewTrace.ReasonCode.INSUFFICIENT_EVIDENCE);
        for (Object value : List.of(request, input, facts, clause, issue)) {
            assertThat(value.toString()).doesNotContain("合成人名", "月薪", "98765", "87654");
        }
        assertThat(json(input).has("localFacts")).isFalse();
        assertThat(json(input).has("privacyAudit")).isFalse();
        assertThat(json(facts).toString()).doesNotContain("Salary", "98765", "87654");
        assertThatThrownBy(() -> new RedactedContractInput(secret, EXCERPT, List.of(), facts,
                new RedactedContractInput.PrivacyAudit(0, false)))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                        ex -> assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.PRIVACY_BLOCKED));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"overallLevel\":\"PASS\"}", "{\"status\":\"COMPLETED\"}", "{\"citations\":[]}",
            "{\"clauses\":[]}", "{\"issues\":[]}"})
    void cannotPublishInconsistentOrDanglingReferences(String patch) throws IOException {
        var data = (ObjectNode) fixture("report-partial");
        data.setAll((ObjectNode) mapper.readTree(patch));
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewReport.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void publicNumbersFollowFirstUseAcrossIssues() throws IOException {
        var data = fixture("report-partial");
        ((ObjectNode) data.at("/issues/0")).putArray("citationNos").add(2);
        ((ObjectNode) data.at("/issues/1")).putArray("citationNos").add(1);
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewReport.class))
                .isInstanceOf(JsonProcessingException.class);
        ((ObjectNode) data.at("/issues/0")).putArray("citationNos").add(1).add(2);
        assertThat(mapper.treeToValue(data, ContractReviewReport.class).citations()).hasSize(2);
    }

    @Test
    void unverifiedIssuesCannotBorrowPublicCitationsOrClaimPass() throws IOException {
        var data = (ObjectNode) fixture("report-insufficient").at("/issues/0");
        data.putArray("citationNos").add(1);
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewIssue.class))
                .isInstanceOf(JsonProcessingException.class);
        data.putArray("citationNos");
        data.put("level", "PASS");
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewIssue.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "SKIPPED"})
    void cannotPublishVerifiedFindingsIfAuditDidNotRunSuccessfully(String auditStatus) throws IOException {
        var data = fixture("report-partial");
        ((ObjectNode) data.at("/review_trace/stages/2")).put("status", auditStatus)
                .put("reason_code", "AUDIT_FAILED").put("output_count", 0);
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewReport.class))
                .isInstanceOf(JsonProcessingException.class);
    }

    @Test
    void partialPassCannotBePresentedAsAllClear() throws IOException {
        var data = (ObjectNode) fixture("report-pass");
        data.put("status", "PARTIAL");
        ((ObjectNode) data.get("review_trace")).put("partial", true);
        ((ObjectNode) data.at("/review_trace/stages/1")).put("status", "PARTIAL").put("reason_code", "TIMEOUT");
        assertThatThrownBy(() -> mapper.treeToValue(data, ContractReviewReport.class))
                .isInstanceOf(JsonProcessingException.class);
        data.putNull("overallLevel");
        assertThat(mapper.treeToValue(data, ContractReviewReport.class).overallLevel()).isNull();
    }

    @ParameterizedTest
    @EnumSource(LegalValidityChecker.Checkpoint.class)
    void checkerContractCarriesParagraphDateAndCheckpoint(LegalValidityChecker.Checkpoint checkpoint) {
        // Stub only. The production checker must also verify version and quote against trusted data.
        LocalDate repeal = LocalDate.of(2025, 9, 1);
        LegalValidityChecker checker = (citation, date, point) -> {
            assertThat(point).isEqualTo(checkpoint);
            assertThat(citation.articleNo()).isEqualTo("第三十二条");
            if (date.isBefore(repeal)) return Verdict.VALID;
            if (citation.paragraphNo() == null) return Verdict.AMBIGUOUS;
            return citation.paragraphNo() == 1 ? Verdict.REPEALED : Verdict.VALID;
        };
        assertThat(checker.check(article32(1), repeal.minusDays(1), checkpoint)).isEqualTo(Verdict.VALID);
        assertThat(checker.check(article32(1), repeal, checkpoint)).isEqualTo(Verdict.REPEALED);
        assertThat(checker.check(article32(2), repeal, checkpoint)).isEqualTo(Verdict.VALID);
        assertThat(checker.check(article32(null), repeal, checkpoint)).isEqualTo(Verdict.AMBIGUOUS);
    }

    private ContractReviewCitation article32(Integer paragraph) {
        return new ContractReviewCitation(1, "劳动争议司法解释（一）", "法释〔2020〕26号", "第三十二条",
                paragraph, "合成测试片段", 10, LocalDate.of(2021, 1, 1), 0.5);
    }

    @Test
    void codesMapToHttpAndSerializeAsSafeErrorData() throws IOException {
        Map<ContractReviewErrorCode, Integer> expected = Map.of(
                ContractReviewErrorCode.DISABLED, 404, ContractReviewErrorCode.INVALID_REQUEST, 400,
                ContractReviewErrorCode.TEXT_TOO_LONG, 413, ContractReviewErrorCode.BODY_TOO_LARGE, 413,
                ContractReviewErrorCode.PRIVACY_BLOCKED, 422, ContractReviewErrorCode.INDEX_MISMATCH, 503,
                ContractReviewErrorCode.SERVICE_UNAVAILABLE, 503, ContractReviewErrorCode.BUDGET_EXCEEDED, 504,
                ContractReviewErrorCode.INTERNAL_ERROR, 500);
        assertThat(expected).hasSize(ContractReviewErrorCode.values().length);
        for (var code : ContractReviewErrorCode.values()) {
            assertThat(code.httpStatus().value()).isEqualTo(expected.get(code));
            assertThat(code.failure().code()).isEqualTo(code);
            var error = json(ApiResponse.error(code.httpStatus().value(), code.message(),
                    new ContractReviewErrorCode.ErrorData(code)));
            assertThat(error.at("/data/errorCode").textValue()).isEqualTo(code.name());
            assertThat(error.at("/code").intValue()).isEqualTo(expected.get(code));
        }
    }
}
