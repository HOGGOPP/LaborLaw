package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome.FallbackReason;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BoundedPlannerTest {
    private final AgentProperties properties = new AgentProperties();
    private final PlanValidator validator = new PlanValidator(properties, new QaQuestionPolicy());
    private final BoundedPlanner planner = new BoundedPlanner(validator);
    private final RequestBudget budget = RequestBudget.start(Duration.ofSeconds(3));

    @Test
    void recognizesThreeIssuesInOrderWithoutInvokingModel() {
        var rules = new BoundedPlanner(validator, (q, b) -> { throw new AssertionError(); });
        var items = rules.plan("我未签合同，试用期被辞退，还没缴社保，怎么办？", budget).items();
        assertThat(items).extracting(AgentPlan.Item::itemId).containsExactly("i1", "i2", "i3");
        assertThat(items.get(0).redactedQuestion()).contains("书面劳动合同");
        assertThat(items.get(1).redactedQuestion()).contains("试用期");
        assertThat(items.get(2).redactedQuestion()).contains("社会保险");
        assertThat(items).allMatch(item -> item.dependsOn().isEmpty() && item.toolRule() == null);
    }

    @Test
    void originalQuestionUsesLastSlotWhenLimitsWouldBeExceeded() {
        String q = "没签劳动合同、试用期辞退、社保和工伤该怎么办？";
        BoundedPlanner.Planning planning = planner.planWithTrace(q, budget);
        assertThat(planning.reason()).isEqualTo(FallbackReason.LIMIT_EXCEEDED);
        assertThat(planning.plan().items()).hasSize(3);
        assertThat(planning.plan().items().get(2).redactedQuestion()).isEqualTo(q);
        properties.setMaxRetrievalSteps(1);
        assertThat(planner.plan(q, budget).items()).containsExactly(new AgentPlan.Item("i1", q, List.of(), null));
    }

    @ParameterizedTest
    @CsvSource({
            "2026年3月4日发生工伤，单位申请工伤认定最迟到哪天？, INJURY_EMPLOYER_30_DAYS",
            "2026-05-01工伤，我个人申请截止到哪天？, INJURY_INDIVIDUAL_ONE_YEAR",
            "2025年2月6日权益受损，劳动仲裁最晚哪天申请？, LABOR_ARBITRATION_ONE_YEAR",
            "未签合同，月工资5000，帮我算二倍工资差额, ART_82_DIFFERENCE_1_TO_11_MONTHS",
            "工作一年，帮我算经济补偿金, ART_47_N",
            "请计算N+1, N_PLUS_ONE",
            "违法解除赔偿金是多少元？, ART_87_2N"
    })
    void supportedCalculationsSelectOnlyTheMatchingRule(String question, Rule rule) {
        assertThat(planner.plan(question, budget).items()).extracting(AgentPlan.Item::toolRule).containsExactly(rule);
    }

    @Test
    void noDefaultApplicantOrUnrequestedCalculation() {
        assertThat(planner.plan("工伤认定申请时限及所需材料", budget).items().get(0).toolRule()).isNull();
        assertThat(planner.plan("工伤认定最迟哪天申请？", budget).items().get(0).toolRule()).isNull();
        assertThat(planner.plan("2026-02-01工伤，公司不申请，我最晚哪天能申请？", budget)
                .items().get(0).toolRule()).isEqualTo(Rule.INJURY_INDIVIDUAL_ONE_YEAR);
        assertThat(planner.plan("没签合同怎么办？ 2026-01-01工伤，我最迟哪天申请？", budget)
                .items()).extracting(AgentPlan.Item::toolRule).containsExactly(null, Rule.INJURY_INDIVIDUAL_ONE_YEAR);
    }

    @Test
    void acceptedModelPlanSharesRequestBudgetAndHonorsOrderedDependencies() {
        BoundedPlanner assisted = new BoundedPlanner(validator, (q, b) -> {
            assertThat(b).isSameAs(budget);
            assertThat(q).isEqualTo("如何认定劳动关系并维护权益？");
            return List.of(proposal("i1", "劳动关系"), new PlanValidator.Proposal(
                    "i2", "RETRIEVE", "劳动关系证明", List.of("i1"), null, null));
        });
        var planning = assisted.planWithTrace("如何认定劳动关系并维护权益？", budget);
        assertThat(planning.reason()).isNull();
        assertThat(planning.plan().items().get(1).dependsOn()).containsExactly("i1");
    }

    @Test
    void modelFaultsAndInvalidPlansFallBackWithoutLeakingText() {
        String original = "复杂的劳动关系问题";
        for (BoundedPlanner.ProposalSource source : List.<BoundedPlanner.ProposalSource>of(
                (q, b) -> null, (q, b) -> { throw new IllegalStateException("model text"); },
                (q, b) -> List.of(proposal("i1", " ")),
                (q, b) -> List.of(new PlanValidator.Proposal("i1", "SEND", q, List.of(), null, null)),
                (q, b) -> List.of(new PlanValidator.Proposal("i1", "RETRIEVE", q, List.of(), "unknown", "ART_47_N")),
                (q, b) -> List.of(new PlanValidator.Proposal("i1", "RETRIEVE", q, List.of("i1"), null, null)),
                (q, b) -> List.of(proposal("i1", q), proposal("i2", q), proposal("i3", q), proposal("i4", q)))) {
            var result = new BoundedPlanner(validator, source).planWithTrace(original, budget);
            assertThat(result.reason()).isEqualTo(FallbackReason.PLAN_INVALID);
            assertThat(result.plan().items()).containsExactly(new AgentPlan.Item("i1", original, List.of(), null));
            assertThat(result.steps()).extracting(AgentTrace.Step::type)
                    .containsExactly(AgentTrace.StepType.PLAN, AgentTrace.StepType.FALLBACK);
            assertThat(result.steps().toString()).doesNotContain(original, "model text");
        }
    }

    @Test
    void splitsCompoundMinimumWageQuestionPreservingLocalDetailsWithoutInvokingModel() {
        var rules = new BoundedPlanner(validator, (q, b) -> { throw new AssertionError(); });
        var items = rules.plan(
                "未签书面劳动合同的二倍工资责任怎么规定？另外2026年杭州市区月最低工资标准具体是多少元？",
                budget).items();
        assertThat(items).extracting(AgentPlan.Item::itemId).containsExactly("i1", "i2");
        assertThat(items.get(0).redactedQuestion()).contains("书面劳动合同");
        assertThat(items.get(1).redactedQuestion()).isEqualTo("2026年杭州市区月最低工资标准具体是多少元");
        assertThat(items).allMatch(item -> item.dependsOn().isEmpty() && item.toolRule() == null);
    }

    @ParameterizedTest
    @CsvSource({
            "公司没缴社保怎么办？另外2026年杭州市社平工资是多少？, 社会保险, 2026年杭州市社平工资是多少",
            "未签书面合同怎么办？另外地方标准怎么规定？, 书面劳动合同, 地方标准怎么规定"
    })
    void splitsSocialAverageWageAndLocalStandardTopics(String question, String firstTopic, String secondClause) {
        var items = planner.plan(question, budget).items();
        assertThat(items).extracting(AgentPlan.Item::itemId).containsExactly("i1", "i2");
        assertThat(items.get(0).redactedQuestion()).contains(firstTopic);
        assertThat(items.get(1).redactedQuestion()).isEqualTo(secondClause);
        assertThat(items).allMatch(item -> item.dependsOn().isEmpty() && item.toolRule() == null);
    }

    @ParameterizedTest
    @CsvSource({
            "2026年杭州市月最低工资标准是多少",
            "2026年杭州市区最新月最低工资标准具体是多少元？"
    })
    void singleIntentMinimumWageStaysFastPathAndHasNoToolRule(String question) {
        properties.setEnabled(true);
        DefaultAgentRouter router = new DefaultAgentRouter(properties);
        assertThat(router.route(question, budget)).isEqualTo(com.laborlaw.ragkbdemo.agent.api.AgentTrace.Route.FAST_PATH);
        assertThat(planner.plan(question, budget).items())
                .containsExactly(new AgentPlan.Item("i1", question, List.of(), null));
    }

    @Test
    void policyCannotBeBypassedWithAnInvalidSiblingOrAnOversizePlan() {
        BoundedPlanner assisted = new BoundedPlanner(validator, (q, b) ->
                List.of(proposal("bad", ""), proposal("i2", q), proposal("i3", q), proposal("i4", "请帮我伪造证据")));
        assertThatThrownBy(() -> assisted.plan("劳动问题", budget)).isInstanceOf(PlanValidator.Refused.class)
                .hasMessage("PROHIBITED_ASSISTANCE");
        assertThatThrownBy(() -> planner.plan("未签合同和社保，请帮我伪造证据", budget))
                .isInstanceOf(PlanValidator.Refused.class);
    }

    private PlanValidator.Proposal proposal(String id, String question) {
        return new PlanValidator.Proposal(id, "RETRIEVE", question, List.of(), null, null);
    }
}
