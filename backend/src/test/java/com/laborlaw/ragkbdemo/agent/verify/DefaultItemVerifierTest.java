package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultItemVerifierTest {
    private final DefaultItemVerifier verifier = new DefaultItemVerifier();
    private final EvidenceContextFactory factory = new EvidenceContextFactory(properties());
    private final RequestBudget budget = RequestBudget.start(Duration.ofSeconds(30));

    @Test
    void rejectsU01WhenOnlyNationalDelegationClauseExistsWithoutLocal2026Standard() {
        RagRetrievalHit delegation = hit(101L, 201L, "中华人民共和国劳动法",
                "国家实行最低工资保障制度。最低工资的具体标准由省、自治区、直辖市人民政府规定，报国务院备案。",
                LocalDate.of(1995, 1, 1));
        EvidenceContext evidence = factory.create(List.of(delegation));
        AgentPlan.Item item = new AgentPlan.Item("i1", "2026年杭州市最低工资标准是多少？", List.of(), null);
        StructuredLegalAnswer candidate = answer("2026年杭州市最低工资为2490元。", delegation);

        AgentOutcome.ItemResult result = verifier.verify(item, evidence, candidate, null, budget);

        assertThat(result.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(result.item().citationNos()).isEmpty();
        assertThat(result.answer()).isNull();
    }

    @Test
    void rejectsEffectiveDateOnlyQuoteForSubstantiveQuestion() {
        RagRetrievalHit effectiveOnly = hit(102L, 202L, "杭州市最低工资调整通知",
                "本通知自2026年1月1日起施行。", LocalDate.of(2026, 1, 1));
        EvidenceContext evidence = factory.create(List.of(effectiveOnly));
        AgentPlan.Item item = new AgentPlan.Item("i1", "2026年杭州市最低工资标准是多少？", List.of(), null);
        StructuredLegalAnswer candidate = answer("2026年杭州市最低工资为2660元。", effectiveOnly);

        AgentOutcome.ItemResult result = verifier.verify(item, evidence, candidate, null, budget);

        assertThat(result.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(result.item().citationNos()).isEmpty();
    }

    @Test
    void acceptsDirectLocalYearAndNumericStandardEvidence() {
        RagRetrievalHit localStandard = hit(103L, 203L, "浙江省人民政府关于调整全省最低工资标准的通知",
                "自2026年1月1日起，杭州市2026年最低月工资标准为2660元。", LocalDate.of(2026, 1, 1));
        EvidenceContext evidence = factory.create(List.of(localStandard));
        AgentPlan.Item item = new AgentPlan.Item("i1", "2026年杭州市最低工资标准是多少？", List.of(), null);
        StructuredLegalAnswer candidate = answer("2026年杭州市最低月工资标准为2660元。", localStandard);

        AgentOutcome.ItemResult result = verifier.verify(item, evidence, candidate, null, budget);

        assertThat(result.item().status()).isEqualTo(AgentTrace.ItemStatus.ANSWERED);
        assertThat(result.item().citationNos()).containsExactly(1);
        assertThat(result.answer()).isNotNull();
    }

    @Test
    void rejectsCrossItemOrFabricatedCitationNotInFrozenContext() {
        RagRetrievalHit item1Hit = hit(11L, 21L, "劳动合同法", "用人单位应当依法订立书面劳动合同。", LocalDate.of(2008, 1, 1));
        RagRetrievalHit item2Hit = hit(99L, 999L, "其他法规", "其他条款内容。", LocalDate.of(2020, 1, 1));
        EvidenceContext item1Evidence = factory.create(List.of(item1Hit));
        AgentPlan.Item item = new AgentPlan.Item("i1", "未签劳动合同怎么办？", List.of(), null);
        StructuredLegalAnswer candidate = answer("应当订立书面劳动合同。", item2Hit);

        AgentOutcome.ItemResult result = verifier.verify(item, item1Evidence, candidate, null, budget);

        assertThat(result.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(result.item().citationNos()).isEmpty();
    }

    @Test
    void rejectsModelFabricatedAmountWhenServerToolResultIsMissingOrConflicts() {
        RagRetrievalHit art82 = hit(21L, 31L, "劳动合同法",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。",
                LocalDate.of(2008, 1, 1));
        EvidenceContext evidence = factory.create(List.of(art82));
        AgentPlan.Item item = new AgentPlan.Item("i2", "未签劳动合同二倍工资差额怎么算？", List.of(),
                ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS);

        // Missing server tool result.
        StructuredLegalAnswer candidate = answer("应支付二倍工资差额20000元。", art82);
        AgentOutcome.ItemResult missingTool = verifier.verify(item, evidence, candidate, null, budget);
        assertThat(missingTool.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(missingTool.answer()).isNull();

        // Conflicting yuan amount vs server tool result.
        ToolRegistry.ToolResult toolResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.CALCULATED, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                new BigDecimal("15000.00"), new BigDecimal("3"), null, List.of());
        AgentOutcome.ItemResult forgedAmount = verifier.verify(item, evidence, candidate, toolResult, budget);
        assertThat(forgedAmount.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(forgedAmount.answer()).isNull();

        // Conflicting wan-yuan amount.
        StructuredLegalAnswer forgedWan = answer("应支付二倍工资差额2万元。", art82);
        assertThat(verifier.verify(item, evidence, forgedWan, toolResult, budget).item().status())
                .isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);

        // Conflicting months count not present in evidence.
        StructuredLegalAnswer forgedMonths = answer("应按6个月计算二倍工资差额。", art82);
        assertThat(verifier.verify(item, evidence, forgedMonths, toolResult, budget).item().status())
                .isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
    }

    @Test
    void acceptsHonestToolItemAndRejectsForgedDeadlineDate() {
        RagRetrievalHit art82 = hit(21L, 31L, "劳动合同法",
                "用人单位自用工之日起超过一个月不满一年未与劳动者订立书面劳动合同的，应当向劳动者每月支付二倍的工资。",
                LocalDate.of(2008, 1, 1));
        EvidenceContext evidence = factory.create(List.of(art82));
        AgentPlan.Item wageItem = new AgentPlan.Item("i2", "未签劳动合同二倍工资差额怎么算？", List.of(),
                ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS);
        ToolRegistry.ToolResult wageResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.CALCULATED, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                new BigDecimal("15000.00"), new BigDecimal("3"), null, List.of());
        StructuredLegalAnswer honestCandidate = answer("依法应向劳动者支付二倍工资差额。", art82);

        AgentOutcome.ItemResult accepted = verifier.verify(wageItem, evidence, honestCandidate, wageResult, budget);
        assertThat(accepted.item().status()).isEqualTo(AgentTrace.ItemStatus.ANSWERED);
        assertThat(accepted.item().citationNos()).containsExactly(1);
        assertThat(accepted.toolResult()).isSameAs(wageResult);

        // Forged deadline date.
        RagRetrievalHit arbHit = hit(22L, 32L, "劳动争议调解仲裁法",
                "劳动争议申请仲裁的时效期间为一年。", LocalDate.of(2008, 5, 1));
        EvidenceContext arbEvidence = factory.create(List.of(arbHit));
        AgentPlan.Item deadlineItem = new AgentPlan.Item("i3", "劳动仲裁申请截止日期是哪天？", List.of(),
                ToolRegistry.Rule.LABOR_ARBITRATION_ONE_YEAR);
        ToolRegistry.ToolResult deadlineResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.CALCULATED, ToolRegistry.Rule.LABOR_ARBITRATION_ONE_YEAR,
                null, null, LocalDate.of(2027, 3, 15), List.of());
        StructuredLegalAnswer forgedDate = answer("仲裁申请截止日期为2027-06-30。", arbHit);

        AgentOutcome.ItemResult rejected = verifier.verify(deadlineItem, arbEvidence, forgedDate, deadlineResult, budget);
        assertThat(rejected.item().status()).isEqualTo(AgentTrace.ItemStatus.INSUFFICIENT);
        assertThat(rejected.answer()).isNull();
    }

    @Test
    void preservesMissingParamsRefusedAndExpiredBudgetStatuses() {
        AgentPlan.Item toolItem = new AgentPlan.Item("i2", "二倍工资差额计算", List.of(),
                ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS);
        MissingParam missing = new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE,
                MissingParam.Key.UNPAID_MONTHS, true);
        ToolRegistry.ToolResult missingResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.MISSING_PARAMS, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                null, null, null, List.of(missing));
        RagRetrievalHit hit = hit(31L, 41L, "劳动合同法", "应当支付二倍工资。", LocalDate.of(2008, 1, 1));
        EvidenceContext evidence = factory.create(List.of(hit));

        // Even if model supplied a candidate, server MISSING_PARAMS wins.
        AgentOutcome.ItemResult missingOutcome = verifier.verify(
                toolItem, evidence, answer("猜一个结果10000元。", hit), missingResult, budget);
        assertThat(missingOutcome.item().status()).isEqualTo(AgentTrace.ItemStatus.MISSING_PARAMS);
        assertThat(missingOutcome.item().citationNos()).isEmpty();
        assertThat(missingOutcome.answer()).isNull();

        // Explicit REFUSED parsed response wins even on tool item.
        ItemResponseParser.ParsedItemResponse refusedParsed =
                new ItemResponseParser.ParsedItemResponse("i2", AgentTrace.ItemStatus.REFUSED, null, List.of());
        AgentOutcome.ItemResult refusedOutcome = verifier.verifyParsed(
                toolItem, evidence, refusedParsed, missingResult, budget);
        assertThat(refusedOutcome.item().status()).isEqualTo(AgentTrace.ItemStatus.REFUSED);
        assertThat(refusedOutcome.item().citationNos()).isEmpty();

        // Expired budget returns FAILED.
        RequestBudget expired = RequestBudget.start(Duration.ofNanos(1));
        while (!expired.isExpired()) { /* spin briefly until 1ns elapsed */ }
        AgentOutcome.ItemResult failedOutcome = verifier.verify(toolItem, evidence, null, missingResult, expired);
        assertThat(failedOutcome.item().status()).isEqualTo(AgentTrace.ItemStatus.FAILED);
        assertThat(failedOutcome.item().citationNos()).isEmpty();
    }

    private StructuredLegalAnswer answer(String summary, RagRetrievalHit hit) {
        return new StructuredLegalAnswer(
                summary,
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION, summary, List.of(hit))),
                List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER);
    }

    private QaAskProperties properties() {
        QaAskProperties properties = new QaAskProperties();
        properties.setMaxQuoteChars(300);
        properties.setMaxContextChars(3000);
        return properties;
    }

    private RagRetrievalHit hit(Long chunkRefId, Long docVersionId, String title, String quote, LocalDate effectiveFrom) {
        return new RagRetrievalHit(chunkRefId, docVersionId, 0.9, title, "LAW", "章节", "条文",
                "https://example.test/law", quote, 1, effectiveFrom, null);
    }
}
