package com.laborlaw.ragkbdemo.contract.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.contract.api.ClauseExtractionResult;
import com.laborlaw.ragkbdemo.contract.api.ContractClause;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.Category;
import com.laborlaw.ragkbdemo.contract.api.ContractClause.MandatoryKey;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewCitation;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewErrorCode;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewReport;
import com.laborlaw.ragkbdemo.contract.api.ContractRiskReviewer;
import com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker;
import com.laborlaw.ragkbdemo.contract.api.ReviewTrace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.Level.*;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.UNVERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewReport.Status.*;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.EXCERPT;
import static com.laborlaw.ragkbdemo.contract.api.ContractReviewRequest.Scope.FULL;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Checkpoint.BEFORE_PUBLICATION;
import static com.laborlaw.ragkbdemo.contract.api.LegalValidityChecker.Verdict.*;
import static com.laborlaw.ragkbdemo.contract.api.ReviewTrace.ReasonCode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultContractComplianceAuditorTest {
    private static final LocalDate DATE = LocalDate.of(2025, 9, 1);
    private static final LocalDate LABOR_LAW_DATE = LocalDate.of(2013, 7, 1);
    private static final String SECRET = "姓名：张三 月薪98765元 chunkRefId=700037";
    private static final ContractClause TRIAL = clause("c1", Category.PROBATION, "合同为期两年，试用期一个月。");
    private static final ContractClause INSURANCE = clause("c2", Category.SOCIAL_INSURANCE, "双方约定无需缴纳社保。");
    private static final String LIMIT = "劳动合同期限一年以上不满三年的，试用期不得超过二个月";
    private static final ContractReviewCitation TRIAL_LAW = law(4, "第十九条", LIMIT);
    private static final ContractReviewCitation INSURANCE_LAW = new ContractReviewCitation(7, "解释（二）", SECRET,
            "第十九条", 1, "无需缴纳社会保险费的，人民法院应当认定该约定或者承诺无效。", 800096L, DATE, 0.8);
    private static final ContractReviewCitation REQUIRED = law(9, "第十七条", "（六）劳动报酬； （七）社会保险；");
    private static final LegalValidityChecker VALIDATOR = (c, d, p) -> VALID;
    private final DefaultContractComplianceAuditor auditor = new DefaultContractComplianceAuditor();

    @Test
    void checksUsedEvidenceAtPublicationAndRenumbersOnlyRetainedDistinctQuotesInOrder() {
        var used = new ArrayList<Integer>();
        var secondTrial = clause("c3", Category.PROBATION, "再次约定试用期。");
        var draft = result(List.of(issue("c2", "SOCIAL_INSURANCE_WAIVER", HIGH, 7),
                        issue("c1", "PROBATION_LIMIT", PASS, 4, 5),
                        issue("c3", "PROBATION_LIMIT", LOW, 11),
                        issue("c3", "PROBATION_LIMIT", MEDIUM, 12)),
                TRIAL_LAW, REQUIRED, INSURANCE_LAW, law(11, "19", "试用期不得超过六个月"),
                law(12, "19", LIMIT), law(5, "第19条", LIMIT));
        var report = audit(full(TRIAL, INSURANCE, secondTrial), draft, (citation, date, point) -> {
            assertThat(date).isEqualTo(DATE);
            assertThat(point).isEqualTo(BEFORE_PUBLICATION);
            used.add(citation.citationNo());
            return VALID;
        });
        assertThat(used).containsExactlyInAnyOrder(7, 4, 11, 12, 5);
        assertThat(report.status()).isEqualTo(COMPLETED);
        assertThat(report.overallLevel()).isEqualTo(HIGH);
        assertThat(report.issues()).extracting(ContractReviewIssue::level).containsExactly(HIGH, PASS, MEDIUM);
        assertThat(report.issues()).extracting(ContractReviewIssue::citationNos)
                .containsExactly(List.of(1), List.of(2), List.of(2));
        assertThat(report.citations()).extracting(ContractReviewCitation::quote)
                .containsExactly(INSURANCE_LAW.quote(), LIMIT);
        assertThat(report.reviewTrace().publicCitationNos()).containsExactly(1, 2);
        assertThat(report.reviewTrace().stages()).extracting(ReviewTrace.Stage::inputCount).containsExactly(1, 3, 4);
        assertThat(report.reviewTrace().stages()).extracting(ReviewTrace.Stage::outputCount).containsExactly(3, 4, 3);
        assertThat(report.disclaimer()).isEqualTo(ContractReviewReport.DISCLAIMER);
    }

    @Test
    void roundsOnlyThePublicRelevanceScoreToFourDecimalPlaces() {
        var evidence = new ContractReviewCitation(1, TRIAL_LAW.sourceTitle(), TRIAL_LAW.sourceLabel(),
                TRIAL_LAW.articleNo(), 1, LIMIT, 12, LABOR_LAW_DATE, 0.032987654321);
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 1)), evidence);
        var report = audit(full(TRIAL), draft, VALIDATOR);
        assertThat(report.citations()).singleElement().satisfies(c -> assertThat(c.relevanceScore()).isEqualTo(.033));
        assertThat(draft.citations().get(0).relevanceScore()).isEqualTo(.032987654321);
    }

    @Test
    void dropsEntireClaimOnUnknownDuplicateOrForeignEvidenceAndKeepsLegitimateOwner() {
        var review = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4),
                        issue("c2", "SOCIAL_INSURANCE_WAIVER", HIGH, 7, 999),
                        issue("c2", "SOCIAL_INSURANCE", HIGH, 4),
                        issue("c2", "OTHER", HIGH, 9),
                        issue("unknown", "PROBATION_LIMIT", HIGH, 4)),
                TRIAL_LAW, INSURANCE_LAW, REQUIRED, REQUIRED);
        var report = audit(full(TRIAL, INSURANCE), review, VALIDATOR);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.reviewTrace().partial()).isTrue();
        assertThat(report.overallLevel()).isNull();
        assertThat(report.citations()).extracting(ContractReviewCitation::quote).containsExactly(LIMIT);
        assertThat(report.issues()).hasSize(4);
        assertThat(report.issues().subList(1, 4)).allSatisfy(DefaultContractComplianceAuditorTest::assertWithdrawn);
        assertThat(report.summary()).contains("风险 0 项", "待核实 3 项");
    }

    @Test
    void doesNotTrustTheFirstClaimantWhenTwoClausesBorrowTheSameDraftNumber() {
        var review = result(List.of(issue("c3", "PROBATION_LIMIT", HIGH, 4),
                issue("c1", "PROBATION_LIMIT", PASS, 4)), TRIAL_LAW);
        var report = audit(full(TRIAL, clause("c3", Category.PROBATION, "试用期六个月。")), review, VALIDATOR);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.overallLevel()).isNull();
        assertWithdrawn(report.issues().get(0));
        assertThat(report.issues().get(1).citationNos()).containsExactly(1);
    }

    @Test
    void rejectsSwappedNumbersEvenWhenBothTopicsAndQuotesMatch() {
        var review = result(List.of(issue("c3", "PROBATION_LIMIT", HIGH, 4),
                issue("c1", "PROBATION_LIMIT", PASS, 6)), TRIAL_LAW, law(6, "19", LIMIT));
        var report = audit(full(TRIAL, clause("c3", Category.PROBATION, "试用期六个月。")), review, VALIDATOR);
        assertThat(report.status()).isEqualTo(INSUFFICIENT);
        assertThat(report.overallLevel()).isNull();
        assertThat(report.issues()).hasSize(2).allSatisfy(DefaultContractComplianceAuditorTest::assertWithdrawn);
        assertThat(report.reviewTrace().partial()).isFalse();
        assertThat(report.reviewTrace().publicCitationNos()).isEmpty();
        assertThat(report.citations()).isEmpty();
    }

    @Test
    void failedItemsStillReserveTheirFrozenSlotsWithConfiguredRetrievalLimit() {
        var review = result(List.of(issue("c2", "PROBATION_LIMIT", MEDIUM, 4)), TRIAL_LAW);
        var extraction = full(TRIAL, clause("c2", Category.PROBATION, "试用期六个月。"));
        var report = new DefaultContractComplianceAuditor(3).audit("r1", DATE, extraction, review,
                VALIDATOR, RequestBudget.start(Duration.ofSeconds(5)));
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.overallLevel()).isEqualTo(MEDIUM);
        assertThat(report.citations()).hasSize(1);
        assertThat(audit(extraction, review, VALIDATOR).status()).isEqualTo(INSUFFICIENT);
    }

    @ParameterizedTest
    @CsvSource({
            "TERM, TERM, 12, 本合同为固定期限劳动合同。, PASS",
            "PROBATION, PROBATION_LIMIT, 19, 试用期为八个月。, HIGH",
            "WORK_CONTENT, WORK_CONTENT, 35, 甲方有权单方调整工作内容。, MEDIUM",
            "WORK_LOCATION, WORK_LOCATION, 35, 甲方有权单方调整工作地点。, MEDIUM",
            "WORKING_HOURS, WORKING_HOURS, 31, 加班一律不支付加班费。, HIGH",
            "REMUNERATION, PAY_TERMS, 18, 工资标准另行协商。, LOW",
            "LABOR_PROTECTION, LABOR_PROTECTION, 32, 劳动者拒绝违章指挥视为违反劳动合同。, HIGH",
            "TRAINING, TRAINING, 22, 违反服务期约定的违约金为培训费用的三倍。, HIGH",
            "CONFIDENTIALITY, CONFIDENTIALITY, 23, 乙方应保守甲方的商业秘密。, PASS",
            "NON_COMPETE, NON_COMPETE_LIMIT, 24, 竞业限制期限为三年。, HIGH",
            "PENALTY, PENALTY, 25, 劳动者辞职必须支付违约金。, HIGH",
            "TERMINATION, TERMINATION, 37, 劳动者不得辞职。, HIGH"
    })
    void supportsAgentTwoRulesWithRealWholeArticleQuotes(Category category, String rule, int article,
                                                        String text, Level level) throws IOException {
        var data = new ObjectMapper().readTree(Path.of("..", "request", "data", "LaborContractLaw.json").toFile());
        var law = data.get(article - 1);
        var citation = new ContractReviewCitation(5, "中华人民共和国劳动合同法", SECRET,
                law.path("title").asText(), null, law.path("full_text").asText(), 800095L, LABOR_LAW_DATE, 0.8);
        var draft = result(List.of(issue("c1", rule, level, 5)), citation);
        var report = audit(full(clause("c1", category, text)), draft, VALIDATOR);
        assertThat(report.status()).isEqualTo(COMPLETED);
        assertThat(report.overallLevel()).isEqualTo(level);
    }

    @ParameterizedTest
    @EnumSource(value = LegalValidityChecker.Verdict.class, names = "VALID", mode = EnumSource.Mode.EXCLUDE)
    void invalidatingOneQuoteWithdrawsEveryReferenceInThatIssue(LegalValidityChecker.Verdict verdict) {
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4, 2)),
                TRIAL_LAW, law(2, "第十九条", "试用期不得超过二个月"));
        var report = audit(full(TRIAL), draft, (c, d, p) -> c.citationNo() == 4 ? VALID : verdict);
        assertThat(report.issues()).singleElement().satisfies(DefaultContractComplianceAuditorTest::assertWithdrawn);
        assertThat(report.citations()).isEmpty();
        assertThat(report.overallLevel()).isNull();
        assertThat(report.status()).isEqualTo(INSUFFICIENT);
    }

    @Test
    void publicationBlocksRepealedAndMixedQuotesEvenWithAPermissiveChecker() {
        var relation = clause("c1", Category.OTHER, "停薪留职人员的劳动关系。");
        String first = "人民法院应当按劳务关系处理。";
        String second = "人民法院应当按劳动关系处理。";
        var draft = result(List.of(issue("c1", "LABOR_RELATION_1", HIGH, 1),
                        issue("c1", "LABOR_RELATION_2", HIGH, 2), issue("c1", "LABOR_RELATION_3", LOW, 3)),
                interpretation(1, 1, first), interpretation(2, 2, first + second), interpretation(3, 2, second));
        var report = audit(full(relation), draft, VALIDATOR);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.overallLevel()).isEqualTo(LOW);
        assertThat(report.issues()).extracting(ContractReviewIssue::unverifiedReasonCode)
                .containsExactly(REPEALED_PROVISION, AMBIGUOUS_PROVISION, null);
        assertThat(report.citations()).extracting(ContractReviewCitation::quote).containsExactly(second);
        assertThat(report.reviewTrace().publicCitationNos()).containsExactly(1);
    }

    @Test
    void onlyAllVerifiedFullCoveragePermitsOverallPass() {
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4)), TRIAL_LAW);
        var complete = audit(full(TRIAL), draft, VALIDATOR);
        assertThat(complete.status()).isEqualTo(COMPLETED);
        assertThat(complete.overallLevel()).isEqualTo(PASS);
        for (var extraction : List.of(full(TRIAL, INSURANCE),
                new ClauseExtractionResult(List.of(TRIAL), List.of(), List.of(), EXCERPT, 1),
                new ClauseExtractionResult(List.of(TRIAL), List.of(), List.of(LOW_CONFIDENCE), FULL, 1),
                new ClauseExtractionResult(List.of(TRIAL), List.of(MandatoryKey.EMPLOYEE), List.of(), FULL, 1))) {
            var report = audit(extraction, draft, VALIDATOR);
            assertThat(report.status()).isEqualTo(PARTIAL);
            assertThat(report.reviewTrace().partial()).isTrue();
            assertThat(report.overallLevel()).isNull();
        }
        assertThat(audit(full(), draft, VALIDATOR).status()).isEqualTo(INSUFFICIENT);
    }

    @Test
    void onlyFullCandidatesWithMatchingLegalSupportCountAsMissing() {
        var extraction = new ClauseExtractionResult(List.of(INSURANCE),
                List.of(MandatoryKey.REMUNERATION, MandatoryKey.EMPLOYEE, MandatoryKey.SOCIAL_INSURANCE),
                List.of(), FULL, 1);
        var insurance = new ContractReviewCitation(1, "解释（二）", SECRET, "第十九条", 1,
                INSURANCE_LAW.quote(), 800096L, DATE, 0.8);
        var draft = result(List.of(issue("c2", "SOCIAL_INSURANCE_WAIVER", MEDIUM, 1),
                issue(null, "MISSING_REMUNERATION", MISSING, 9),
                issue(null, "MISSING_EMPLOYEE", MISSING, 13),
                issue(null, "MISSING_SOCIAL_INSURANCE", MISSING, 18)), insurance, REQUIRED,
                law(13, "第十七条", REQUIRED.quote()), law(18, "第十七条", REQUIRED.quote()));
        var report = audit(extraction, draft, VALIDATOR);
        assertThat(report.overallLevel()).isEqualTo(MEDIUM);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.issues()).extracting(ContractReviewIssue::verificationStatus)
                .containsExactly(VERIFIED, VERIFIED, UNVERIFIED, UNVERIFIED);
        assertThat(report.summary()).contains("风险 1 项", "缺失必备项 1 项", "待核实 2 项");
        var excerpt = new ClauseExtractionResult(List.of(INSURANCE), List.of(), List.of(), EXCERPT, 1);
        assertThat(audit(excerpt, draft, VALIDATOR).issues()).extracting(ContractReviewIssue::level)
                .containsExactly(MEDIUM);
    }

    @Test
    void missingOutranksPassButAnUnverifiedDraftNeverCountsAsRisk() {
        var extraction = new ClauseExtractionResult(List.of(TRIAL), List.of(MandatoryKey.REMUNERATION),
                List.of(), FULL, 1);
        var unverified = new ContractReviewIssue("draft", "c1", "UNKNOWN", HIGH, UNVERIFIED, SECRET,
                List.of(), SECRET, RETRIEVAL_FAILED);
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4), unverified,
                issue(null, "MISSING_REMUNERATION", MISSING, 9)), REQUIRED, TRIAL_LAW);
        var report = audit(extraction, draft, VALIDATOR);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.overallLevel()).isEqualTo(MISSING);
        assertThat(report.issues().get(1).unverifiedReasonCode()).isEqualTo(RETRIEVAL_FAILED);
        assertThat(report.summary()).contains("风险 0 项", "通过 1 项", "缺失必备项 1 项", "待核实 1 项");
        assertThat(report.citations()).extracting(ContractReviewCitation::documentVersionId)
                .containsExactly(1L, 1L);
    }

    @Test
    void incompleteExtractionCannotProveAbsenceAndPartialReviewCannotPass() {
        var extraction = new ClauseExtractionResult(List.of(TRIAL), List.of(MandatoryKey.REMUNERATION),
                List.of(LOW_CONFIDENCE), FULL, 1);
        var draft = new ContractRiskReviewer.Result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4),
                issue(null, "MISSING_REMUNERATION", MISSING, 9)), List.of(REQUIRED, TRIAL_LAW), List.of(TIMEOUT), 12);
        var report = audit(extraction, draft, VALIDATOR);
        assertThat(report.status()).isEqualTo(PARTIAL);
        assertThat(report.overallLevel()).isNull();
        assertWithdrawn(report.issues().get(1));
        assertThat(report.summary()).contains("缺失必备项 0 项", "待核实 1 项");
        assertThat(report.reviewTrace().stages().get(0).reasonCode()).isEqualTo(LOW_CONFIDENCE);
        assertThat(report.reviewTrace().stages().get(1).reasonCode()).isEqualTo(TIMEOUT);
    }

    @Test
    void durationLimitCannotProveTrialOnlyClauseAndCompensationCannotProveEligibility() {
        var trial = clause("c1", Category.PROBATION, "本合同仅约定试用期两个月。");
        var scope = clause("c2", Category.NON_COMPETE, "无保密义务仍约定竞业限制。");
        var wrong = result(List.of(issue("c1", "PROBATION_LIMIT", HIGH, 1),
                        issue("c2", "NON_COMPETE_SCOPE", HIGH, 6)),
                law(1, "第十九条", LIMIT),
                law(6, "第二十三条", "在竞业限制期限内按月给予劳动者经济补偿。"));
        assertThat(audit(full(trial, scope), wrong, VALIDATOR).citations()).isEmpty();
        var right = result(wrong.issues(), law(1, "第十九条", "劳动合同仅约定试用期的，试用期不成立。"),
                law(6, "第二十四条", "竞业限制的人员限于用人单位的高级管理人员、高级技术人员和其他负有保密义务的人员。"));
        assertThat(audit(full(trial, scope), right, VALIDATOR).citations()).hasSize(2);
    }

    @Test
    void aTopicMentionOrAnUnrelatedClauseIsNotDirectSupport() {
        var draft = result(List.of(issue("c1", "PROBATION", HIGH, 1),
                issue("c1", "PROBATION_LIMIT", HIGH, 2),
                issue("c1", "SOCIAL_INSURANCE_WAIVER", HIGH, 3)),
                new ContractReviewCitation(3, "解释（二）", SECRET, "19", 1, INSURANCE_LAW.quote(), 800096L, DATE, 1),
                law(1, "第十九条", "试用期"), law(2, "第二十条", "劳动者在试用期的工资不得低于"));
        var report = audit(full(TRIAL), draft, VALIDATOR);
        assertThat(report.issues()).hasSize(3).allSatisfy(DefaultContractComplianceAuditorTest::assertWithdrawn);
        assertThat(report.citations()).isEmpty();
        assertThat(report.status()).isEqualTo(INSUFFICIENT);
    }

    @Test
    void safePublicJsonHasNoInternalKeysDraftTextOrUnverifiedSeverity() {
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", PASS, 4),
                issue("c2", "SOCIAL_INSURANCE_WAIVER", HIGH, 7)), TRIAL_LAW, INSURANCE_LAW);
        var report = audit(full(TRIAL, INSURANCE), draft, (c, d, p) -> {
            if (c == INSURANCE_LAW) throw new IllegalArgumentException(SECRET);
            return VALID;
        });
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withUserConfiguration(PublicIssueSerializer.class).run(context -> {
                    var mapper = context.getBean(ObjectMapper.class);
                    var json = mapper.readTree(mapper.writeValueAsBytes(report));
                    assertThat(json.at("/issues/0/level").textValue()).isEqualTo("PASS");
                    assertThat(json.at("/issues/1/level").isNull()).isTrue();
                    assertThat(json.at("/issues/1/citationNos").isEmpty()).isTrue();
                    assertThat(json.at("/review_trace/public_citation_nos/0").intValue()).isOne();
                    assertThat(json.toString()).doesNotContain("张三", "98765", "chunkRefId", "700037", "800095");
                    assertThat(json.get("review_trace").toString()).doesNotContain("试用期", "社保", "documentVersionId");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"姓名：张三", "月薪９８７６５元", "联系电话 138 0013 8000", "a@example.com",
            "chunkRefId=2", "documentVersionId=123", "开户行账号：6222001234567890"})
    void blocksUnsafeExtractsBeforePublication(String unsafe) {
        assertThatThrownBy(() -> audit(full(clause("c1", Category.OTHER, unsafe)), result(List.of()), VALIDATOR))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                        ex -> assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.PRIVACY_BLOCKED));
    }

    @Test
    void keepsDatesAndUpstreamPrivacyPlaceholdersInRedactedSpans() {
        var clause = clause("c1", Category.TERM, "合同期自2025-09-01至2027-08-31，月薪[金额]。");
        var parties = clause("c2", Category.PARTIES, "甲方：[单位]，乙方：[姓名]，手机号：[REDACTED_MOBILE]。");
        var report = audit(full(clause, parties), result(List.of()), VALIDATOR);
        assertThat(report.clauses()).containsExactly(clause, parties);
        assertThat(report.status()).isEqualTo(INSUFFICIENT);
    }

    @Test
    void pairedMandatoryKeysRequireBothHalvesToBePresent() {
        var contentOnly = clause("c1", Category.WORK_CONTENT, "工作内容为核对发运单。");
        var hoursOnly = clause("c2", Category.WORKING_HOURS, "实行标准工时，每日八小时。");
        var extraction = new ClauseExtractionResult(List.of(contentOnly, hoursOnly),
                List.of(MandatoryKey.WORK_CONTENT_AND_LOCATION, MandatoryKey.HOURS_AND_LEAVE), List.of(), FULL, 1);
        var draft = result(List.of(
                issue(null, "MISSING_WORK_CONTENT_AND_LOCATION", MISSING, 11),
                issue(null, "MISSING_HOURS_AND_LEAVE", MISSING, 16)),
                law(11, "第十七条", "劳动合同应当具备以下条款：（四）工作内容和工作地点；（五）工作时间和休息休假；"),
                law(16, "第十七条", "劳动合同应当具备以下条款：（四）工作内容和工作地点；（五）工作时间和休息休假；"));
        var report = audit(extraction, draft, VALIDATOR);
        assertThat(report.issues()).extracting(ContractReviewIssue::verificationStatus)
                .containsExactly(VERIFIED, VERIFIED);
        assertThat(report.issues()).extracting(ContractReviewIssue::level)
                .containsExactly(MISSING, MISSING);
        assertThat(report.overallLevel()).isEqualTo(MISSING);
    }

    @Test
    void exhaustedBudgetAndTypedFailuresNeverReturnAnUnauditedDraft() {
        var draft = result(List.of(issue("c1", "PROBATION_LIMIT", HIGH, 4)), TRIAL_LAW);
        assertThatThrownBy(() -> auditor.audit("r1", DATE, full(TRIAL), draft, VALIDATOR,
                RequestBudget.start(Duration.ofNanos(1))))
                .isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                        ex -> assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.BUDGET_EXCEEDED));
        assertThatThrownBy(() -> audit(full(TRIAL), draft, (c, d, p) -> {
            throw ContractReviewErrorCode.INDEX_MISMATCH.failure();
        })).isInstanceOfSatisfying(ContractReviewErrorCode.Failure.class,
                ex -> assertThat(ex.code()).isEqualTo(ContractReviewErrorCode.INDEX_MISMATCH));
    }

    private static void assertWithdrawn(ContractReviewIssue issue) {
        assertThat(issue.verificationStatus()).isEqualTo(UNVERIFIED);
        assertThat(issue.citationNos()).isEmpty();
        assertThat(issue.reason()).doesNotContain(SECRET);
        assertThat(issue.suggestion()).doesNotContain(SECRET);
        assertThat(issue.unverifiedReasonCode()).isNotNull();
    }

    private static ClauseExtractionResult full(ContractClause... clauses) {
        return new ClauseExtractionResult(List.of(clauses), List.of(), List.of(), FULL, 10);
    }

    private static ContractClause clause(String id, Category category, String excerpt) {
        return new ContractClause(id, "条款", category, 0, 0, excerpt.length(), excerpt, 0.96, null);
    }

    private static ContractReviewCitation law(int no, String article, String quote) {
        return new ContractReviewCitation(no, "劳动合同法", SECRET, article, 1, quote, 800095L, LABOR_LAW_DATE, 0.9);
    }

    private static ContractReviewCitation interpretation(int no, Integer paragraph, String quote) {
        return new ContractReviewCitation(no, "解释（一）", SECRET, "第32条", paragraph, quote,
                800097L, LocalDate.of(2021, 1, 1), 0.9);
    }

    private static ContractReviewIssue issue(String clause, String rule, Level level, Integer... refs) {
        return new ContractReviewIssue(SECRET, clause, rule, level, VERIFIED, SECRET, List.of(refs), SECRET, null);
    }

    private static ContractRiskReviewer.Result result(List<ContractReviewIssue> issues, ContractReviewCitation... refs) {
        return new ContractRiskReviewer.Result(issues, List.of(refs), List.of(), 12);
    }

    private ContractReviewReport audit(ClauseExtractionResult extraction, ContractRiskReviewer.Result draft,
                                       LegalValidityChecker checker) {
        return auditor.audit("r1", DATE, extraction, draft, checker, RequestBudget.start(Duration.ofSeconds(20)));
    }
}
