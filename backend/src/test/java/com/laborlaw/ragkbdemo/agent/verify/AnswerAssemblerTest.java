package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import com.laborlaw.ragkbdemo.service.StructuredLegalAnswerParser;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnswerAssemblerTest {
    private final AnswerAssembler assembler = new AnswerAssembler(new EvidenceContextFactory(properties()));

    @Test
    void partialCompletionAllowedOnlyWhenSupportsAgentTraceIsTrueAndNeverLeaksUnsupportedText() {
        RagRetrievalHit hit1 = hit(11L, 21L, "劳动合同法第八十二条内容");
        StructuredLegalAnswer ans1 = new StructuredLegalAnswer(
                "未签书面劳动合同满一个月应支付二倍工资。",
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "用人单位应支付二倍工资。", List.of(hit1))),
                List.of("保留考勤与工资流水"),
                List.of("劳动合同或入职证明"),
                List.of("注意一年仲裁时效", "风险2", "风险3", "风险4", "风险5"),
                StructuredLegalAnswer.FIXED_DISCLAIMER);
        ToolRegistry.ToolResult toolResult1 = new ToolRegistry.ToolResult(
                ToolRegistry.Status.CALCULATED, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                new BigDecimal("15000.00"), new BigDecimal("3"), null, List.of());

        StructuredLegalAnswer leakedAttempt = new StructuredLegalAnswer(
                "SECRET_UNSUPPORTED_SUMMARY_2490",
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION,
                        "SECRET_UNSUPPORTED_CLAIM", List.of(hit(99L, 99L, "bad")))),
                List.of("SECRET_ACTION_STEP"),
                List.of("SECRET_EVIDENCE"),
                List.of("SECRET_CAUTION"),
                StructuredLegalAnswer.FIXED_DISCLAIMER);

        MissingParam missingParam = new MissingParam("i3", ToolRegistry.Tool.CALC_DEADLINE,
                MissingParam.Key.EVENT_DATE, true);
        ToolRegistry.ToolResult missingTool = new ToolRegistry.ToolResult(
                ToolRegistry.Status.MISSING_PARAMS, ToolRegistry.Rule.LABOR_ARBITRATION_ONE_YEAR,
                null, null, null, List.of(missingParam));

        List<AgentOutcome.ItemResult> results = List.of(
                new AgentOutcome.ItemResult(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)), ans1, toolResult1),
                new AgentOutcome.ItemResult(new AgentTrace.Item("i2", AgentTrace.ItemStatus.INSUFFICIENT, List.of()), leakedAttempt, null),
                new AgentOutcome.ItemResult(new AgentTrace.Item("i3", AgentTrace.ItemStatus.MISSING_PARAMS, List.of()), null, missingTool)
        );

        AnswerAssembler.AssembledAnswer assembled = assembler.assemble(
                AgentTrace.Route.AGENT,
                List.of(new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 1, 12L)),
                results,
                true);

        assertThat(assembled.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(assembled.partial()).isTrue();
        assertThat(assembled.publicCitationNos()).containsExactly(1);
        assertThat(assembled.answer().disclaimer()).isEqualTo(StructuredLegalAnswer.FIXED_DISCLAIMER);
        // Server tool values injected into final answer text.
        assertThat(assembled.answer().conclusionSummary())
                .contains("15000.00元", "3个月", "i2", "i3")
                .doesNotContain("SECRET_UNSUPPORTED_SUMMARY_2490");
        assertThat(assembled.answer().actionSteps()).doesNotContain("SECRET_ACTION_STEP");
        assertThat(assembled.answer().evidenceChecklist()).doesNotContain("SECRET_EVIDENCE");
        // Reserved slot in cautions guarantees partial disclosure appears within MAX_CAUTIONS.
        assertThat(assembled.answer().cautions()).hasSize(StructuredLegalAnswerParser.MAX_CAUTIONS);
        assertThat(assembled.answer().cautions().get(assembled.answer().cautions().size() - 1))
                .contains("i2", "i3")
                .doesNotContain("SECRET_CAUTION");

        AgentTrace trace = assembled.agentTrace();
        assertThat(trace).isNotNull();
        assertThat(trace.partial()).isTrue();
        assertThat(trace.items()).extracting(AgentTrace.Item::status)
                .containsExactly(AgentTrace.ItemStatus.ANSWERED, AgentTrace.ItemStatus.INSUFFICIENT,
                        AgentTrace.ItemStatus.MISSING_PARAMS);
        assertThat(trace.items().get(0).citationNos()).containsExactly(1);
        assertThat(trace.missingParams()).containsExactly(missingParam);
        // Ensure trace validates cleanly against public citations.
        trace.validateCitations(assembled.publicCitationNos());
        // Completion conversion succeeds.
        AgentOutcome.Completion completion = assembler.toCompletion(
                assembled, new ChatGenerationResponse("raw", "model", "stop", 10, 20), Duration.ofMillis(50));
        assertThat(completion.evidence().blocks()).hasSize(1);
    }

    @Test
    void legacyClientDowngradesAnyPartialResultToInsufficientWithEmptyCitationsAndNoTrace() {
        RagRetrievalHit hit1 = hit(11L, 21L, "支持项证据");
        StructuredLegalAnswer ans1 = new StructuredLegalAnswer(
                "部分支持结论",
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION, "结论", List.of(hit1))),
                List.of("步骤"), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER);
        List<AgentOutcome.ItemResult> results = List.of(
                new AgentOutcome.ItemResult(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)), ans1, null),
                new AgentOutcome.ItemResult(new AgentTrace.Item("i2", AgentTrace.ItemStatus.INSUFFICIENT, List.of()), null, null)
        );

        AnswerAssembler.AssembledAnswer assembled = assembler.assemble(results, false);

        assertThat(assembled.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(assembled.partial()).isFalse();
        assertThat(assembled.answer()).isNull();
        assertThat(assembled.publicCitationNos()).isEmpty();
        assertThat(assembled.evidence().blocks()).isEmpty();
        assertThat(assembled.agentTrace()).isNull();
        assertThatThrownBy(() -> assembler.toCompletion(
                assembled, new ChatGenerationResponse("raw", "m", "stop", 1, 1), Duration.ofMillis(1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void allMissingParamsReturnsInsufficientWithEmptyCitationsAndPublicMissingParamDescriptors() {
        MissingParam param = new MissingParam("i1", ToolRegistry.Tool.CALC_DOUBLE_WAGE,
                MissingParam.Key.UNPAID_MONTHS, true);
        ToolRegistry.ToolResult toolResult = new ToolRegistry.ToolResult(
                ToolRegistry.Status.MISSING_PARAMS, ToolRegistry.Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS,
                null, null, null, List.of(param, param));

        AnswerAssembler.AssembledAnswer assembled = assembler.assemble(List.of(
                new AgentOutcome.ItemResult(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of()), null, toolResult)
        ), true);

        assertThat(assembled.status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
        assertThat(assembled.partial()).isFalse();
        assertThat(assembled.publicCitationNos()).isEmpty();
        assertThat(assembled.answer()).isNull();
        assertThat(assembled.agentTrace()).isNotNull();
        assertThat(assembled.agentTrace().partial()).isFalse();
        assertThat(assembled.agentTrace().missingParams()).containsExactly(param);
    }

    @Test
    void renumbersPublicCitationsAcrossMultipleAnsweredItemsAndSupportsLegacyFullCompletion() {
        RagRetrievalHit shared = hit(11L, 21L, "共享法条");
        RagRetrievalHit second = hit(12L, 22L, "第二条法条");
        StructuredLegalAnswer ans1 = new StructuredLegalAnswer("结论一",
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION, "主张一", List.of(shared))),
                List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER);
        StructuredLegalAnswer ans2 = new StructuredLegalAnswer("结论二",
                List.of(new StructuredLegalAnswer.Claim(1, StructuredLegalAnswer.ClaimType.CONCLUSION, "主张二", List.of(second, shared))),
                List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER);

        List<AgentOutcome.ItemResult> results = List.of(
                new AgentOutcome.ItemResult(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)), ans1, null),
                new AgentOutcome.ItemResult(new AgentTrace.Item("i2", AgentTrace.ItemStatus.ANSWERED, List.of(1, 2)), ans2, null)
        );

        AnswerAssembler.AssembledAnswer optedIn = assembler.assemble(results, true);
        assertThat(optedIn.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(optedIn.partial()).isFalse();
        assertThat(optedIn.publicCitationNos()).containsExactly(1, 2);
        assertThat(optedIn.agentTrace().items().get(0).citationNos()).containsExactly(1);
        assertThat(optedIn.agentTrace().items().get(1).citationNos()).containsExactly(1, 2);
        assertThat(optedIn.answer().claims()).extracting(StructuredLegalAnswer.Claim::claimNo).containsExactly(1, 2);

        AnswerAssembler.AssembledAnswer legacy = assembler.assemble(results, false);
        assertThat(legacy.status()).isEqualTo(QaAnswerStatus.COMPLETED);
        assertThat(legacy.partial()).isFalse();
        assertThat(legacy.agentTrace()).isNull();
        assertThat(legacy.publicCitationNos()).containsExactly(1, 2);
    }

    private QaAskProperties properties() {
        QaAskProperties properties = new QaAskProperties();
        properties.setMaxQuoteChars(200);
        properties.setMaxContextChars(4000);
        return properties;
    }

    private RagRetrievalHit hit(Long chunkRefId, Long docVersionId, String quote) {
        return new RagRetrievalHit(chunkRefId, docVersionId, 0.9, "劳动合同法", "LAW", "章节", "条文",
                "https://example.test/law", quote, 1, LocalDate.of(2008, 1, 1), null);
    }
}
