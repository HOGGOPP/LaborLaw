package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlanValidatorTest {
    private final AgentProperties properties = new AgentProperties();
    private final PlanValidator validator = new PlanValidator(properties, new QaQuestionPolicy());

    @Test
    void enforcesActionToolAndRuleAsOneClosedContract() {
        var accepted = validator.fromModel(List.of(proposal("i1", "RETRIEVE", List.of(),
                "calc_severance", "N_PLUS_ONE")));
        assertThat(accepted.items().get(0).toolRule()).isEqualTo(Rule.N_PLUS_ONE);
        for (var invalid : List.of(
                proposal("i1", "TOOL", List.of(), null, null),
                proposal("i1", "RETRIEVE", List.of(), null, "ART_47_N"),
                proposal("i1", "RETRIEVE", List.of(), "calc_deadline", "ART_47_N"),
                proposal("i1", "RETRIEVE", List.of(), "calc_deadline", "OTHER"),
                proposal("i1", "RETRIEVE", List.of(), "calc_severance", null))) {
            assertThatThrownBy(() -> validator.fromModel(List.of(invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rejectsCyclesDuplicateIdsAndUntrustedItemIdentifiers() {
        var first = proposal("i1", "RETRIEVE", List.of(), null, null);
        assertThatThrownBy(() -> validator.fromModel(List.of(first, first)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.fromModel(List.of(
                proposal("i1", "RETRIEVE", List.of("i2"), null, null),
                proposal("i2", "RETRIEVE", List.of("i1"), null, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.fromModel(List.of(
                proposal("wage-8900", "RETRIEVE", List.of(), null, null))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksTypedPlansAndModelProposalsAgainstConfiguredBound() {
        properties.setMaxRetrievalSteps(1);
        assertThatThrownBy(() -> validator.validate(new AgentPlan(List.of(
                new AgentPlan.Item("i1", "问题一", List.of(), null),
                new AgentPlan.Item("i2", "问题二", List.of("i1"), null)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.fromModel(List.of(
                proposal("i1", "RETRIEVE", List.of(), null, null),
                proposal("i2", "RETRIEVE", List.of(), null, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.fromModel(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void policyOnEveryTypedSubquestionRejectsTheWholePlan() {
        var plan = new AgentPlan(List.of(new AgentPlan.Item("i1", "仲裁时效", List.of(), null),
                new AgentPlan.Item("i2", "教我销毁劳动争议证据", List.of(), null)));
        assertThatThrownBy(() -> validator.validate(plan)).isInstanceOf(PlanValidator.Refused.class);
    }

    private PlanValidator.Proposal proposal(String id, String action, List<String> dependencies,
                                            String tool, String rule) {
        return new PlanValidator.Proposal(id, action, "补偿金如何计算", dependencies, tool, rule);
    }
}
