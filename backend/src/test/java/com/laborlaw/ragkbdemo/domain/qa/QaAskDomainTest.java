package com.laborlaw.ragkbdemo.domain.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentOutcome;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.security.SessionTokenService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QaAskDomainTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String ANSWER_ID = "01K0EXAMPLEANSWERPUBLIC000";
    private static final LocalDate DATE = LocalDate.of(2026, 7, 25);

    @Test
    void normalizesCommandFieldsButPreservesThePresentedSessionTokenExactly() {
        SessionTokenService tokenService = new SessionTokenService();
        SessionTokenService.SessionToken issued = tokenService.issue();
        String wrappedToken = " " + issued.rawToken() + " ";

        QaAskCommand newSession = new QaAskCommand(null, "new-request", "question", "CN", DATE, null);
        QaAskCommand command = new QaAskCommand("  " + SESSION_ID + "  ", "  request-1  ", "  question  ", " CN ", DATE, wrappedToken);
        QaAskCommand absentToken = new QaAskCommand(SESSION_ID, "request-2", "question", "CN", DATE, null);

        assertThat(newSession.sessionId()).isNull();
        assertThat(newSession.supportsAgentTrace()).isFalse();
        assertThat(newSession.continuation()).isNull();
        assertThat(command.sessionId()).isEqualTo(SESSION_ID);
        assertThat(command.clientRequestId()).isEqualTo("request-1");
        assertThat(command.question()).isEqualTo("question");
        assertThat(command.jurisdictionCode()).isEqualTo("CN");
        assertThat(command.sessionToken()).isEqualTo(wrappedToken);
        assertThat(tokenService.matches(command.sessionToken(), issued.sha256())).isFalse();
        assertThat(absentToken.sessionToken()).isNull();
        assertThatThrownBy(() -> new QaAskCommand("not-a-public-id", "id", "question", "CN", DATE, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("sessionId must be a 26-character public ID");
    }

    @Test
    void copiesResultListsAndAcceptsOnlySafeDiagnosticEnums() {
        List<String> actionSteps = new ArrayList<>(List.of(" step "));
        QaAskCitation citation = citation(1, 11L, 22L);
        QaAskResult result = new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.COMPLETED,
                " conclusion ", actionSteps, List.of(" proof "), List.of(" caution "),
                " disclaimer ", List.of(citation), false, " ignored ");
        QaAskResult degraded = new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.FAILED,
                null, List.of(), List.of(), List.of(), null, List.of(), true, " chat_timeout ");
        actionSteps.clear();

        assertThat(result.conclusionSummary()).isEqualTo("conclusion");
        assertThat(result.agentTrace()).isNull();
        assertThat(result.actionSteps()).containsExactly("step");
        assertThatThrownBy(() -> result.actionSteps().add("another")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(result.diagnosticCode()).isNull();
        assertThat(degraded.diagnosticCode()).isEqualTo("CHAT_TIMEOUT");
        assertThatThrownBy(() -> new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.FAILED,
                null, List.of(), List.of(), List.of(), null, List.of(), true,
                "provider raw response: credentials and body"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("diagnosticCode must be a known QA diagnostic");
        assertThatThrownBy(() -> citation(0, 11L, 22L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> citation(1, 0L, 22L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> citation(1, 11L, 0L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preservesLegacyPreparationAndOnlyAllowsPartialCompletedAnswers() {
        QaAskPreparation preparation = new QaAskPreparation(1, SESSION_ID, null, 2, 3, 4, ANSWER_ID,
                5, 6, "template", "safe", QaAskPreparation.Disposition.NEW, null);
        assertThat(preparation.supportsAgentTrace()).isFalse();
        assertThat(preparation.continuation()).isNull();
        assertThat(QaAnswerStatus.values()).containsExactlyInAnyOrder(QaAnswerStatus.GENERATING,
                QaAnswerStatus.COMPLETED, QaAnswerStatus.INSUFFICIENT, QaAnswerStatus.REFUSED, QaAnswerStatus.FAILED);
        AgentTrace partial = new AgentTrace(AgentTrace.Route.AGENT, true, List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.INSUFFICIENT, List.of())), List.of());
        assertThatThrownBy(() -> new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.INSUFFICIENT,
                null, null, null, null, null, List.of(citation(1, 2, 3)), false, null, partial))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("COMPLETED");
        assertThatThrownBy(() -> new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.COMPLETED,
                null, null, null, null, null, List.of(citation(7, 1, 2)), false, null, partial))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("non-public citation");
    }

    @Test
    void typedCardsRebuildDisplayMetadataWithoutAcceptingPrivateText() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        String card = """
                {"item_id":"i1","tool":"calc_deadline","key":"applicant","required":true,
                 "type":"private","label":"private","format":"private","constraints":{"salary":"12345.67"},
                 "options":["private"]}
                """;
        MissingParam applicant = mapper.readValue(card, MissingParam.class);
        JsonNode publicCard = mapper.valueToTree(applicant);
        assertThat(publicCard.path("type").asText()).isEqualTo("enum");
        assertThat(publicCard.path("label").asText()).isEqualTo("申请主体");
        assertThat(publicCard.path("format").asText()).isEqualTo("single");
        assertThat(publicCard.path("options").get(0).asText()).isEqualTo("EMPLOYER");
        assertThat(publicCard.has("constraints")).isFalse();
        assertThat(publicCard.toString()).doesNotContain("private", "12345.67");
        assertThatThrownBy(() -> mapper.readValue(card.replace("calc_deadline", "unknown"), MissingParam.class))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> mapper.readValue(card.replace("applicant", "personal_id"), MissingParam.class))
                .isInstanceOf(IOException.class);
    }

    @Test
    void traceRoundTripsOnlyControlledFieldsAndCopiesNestedLists() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<Integer> citations = new ArrayList<>(List.of(1));
        List<AgentTrace.Item> items = new ArrayList<>(List.of(
                new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, citations),
                new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())));
        AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, true,
                List.of(new AgentTrace.Step(AgentTrace.StepType.TOOL, "i2", ToolRegistry.Tool.CALC_SEVERANCE, null, 7)),
                items, List.of(new MissingParam("i2", ToolRegistry.Tool.CALC_SEVERANCE, MissingParam.Key.MONTHLY_WAGE, true)));
        citations.clear();
        items.clear();
        JsonNode json = mapper.valueToTree(trace);
        assertThat(json.at("/steps/0/tool").asText()).isEqualTo("calc_severance");
        assertThat(json.at("/steps/0/hit_count").isMissingNode()).isTrue();
        assertThat(json.at("/steps/0/elapsed_ms").asLong()).isEqualTo(7L);
        assertThat(json.at("/items/0/citation_nos/0").asInt()).isEqualTo(1);
        assertThat(json.at("/missing_params/0/key").asText()).isEqualTo("monthly_wage");
        assertThat(json.at("/missing_params/0/required").asBoolean()).isTrue();
        assertThat(json.at("/missing_params/0/options").isMissingNode()).isTrue();
        assertThat(mapper.treeToValue(json, AgentTrace.class)).isEqualTo(trace);
        assertThatThrownBy(() -> trace.items().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new AgentTrace(2, trace.route(), true, trace.steps(), trace.items(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentTrace.Item("123456789012345678", AgentTrace.ItemStatus.FAILED, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(0)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void continuationIsARequestOnlyImmutableCamelCaseValue() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        Map<MissingParam.Key, String> params = new HashMap<>(Map.of(MissingParam.Key.MONTHLY_WAGE, "12345.67"));
        Continuation continuation = new Continuation(SESSION_ID, "i1", params);
        ToolRegistry.ToolInvocation invocation = new ToolRegistry.ToolInvocation("i1", ToolRegistry.Rule.ART_47_N, params);
        params.clear();
        assertThat(invocation.tool()).isEqualTo(ToolRegistry.Tool.CALC_SEVERANCE);
        assertThat(invocation.params()).isEqualTo(continuation.params());
        assertThat(invocation.toString()).doesNotContain("12345.67");
        assertThatThrownBy(() -> continuation.params().clear()).isInstanceOf(UnsupportedOperationException.class);
        String json = mapper.writeValueAsString(continuation);
        assertThat(json).contains("\"parentAnswerId\"", "\"itemId\"", "\"params\":{\"monthly_wage\":\"12345.67\"}");
        assertThat(mapper.readValue(json, Continuation.class)).isEqualTo(continuation);
        assertThatThrownBy(() -> new QaAskCommand(null, "id", "question", "CN", DATE, null, true, continuation))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaAskCommand(SESSION_ID, "id", "question", "CN", DATE, null, false, continuation))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void plansEnforceDependencyOrderAndOutcomesCannotBeMutatedByWorkers() {
        AgentPlan.Item first = new AgentPlan.Item("i1", "first", List.of(), null);
        List<String> dependencies = new ArrayList<>(List.of("i1"));
        AgentPlan.Item second = new AgentPlan.Item("i2", "second", dependencies, ToolRegistry.Rule.ART_87_2N);
        dependencies.clear();
        List<AgentPlan.Item> source = new ArrayList<>(List.of(first, second));
        AgentPlan plan = new AgentPlan(source);
        source.clear();
        assertThat(plan.items()).containsExactly(first, second);
        assertThat(second.dependsOn()).containsExactly("i1");
        assertThatThrownBy(() -> new AgentPlan(List.of(second, first))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentPlan(List.of(first, first))).isInstanceOf(IllegalArgumentException.class);
        AgentOutcome outcome = new AgentOutcome(plan, new ArrayList<>(), null, null, null,
                AgentOutcome.FallbackReason.BUDGET_EXHAUSTED);
        assertThatThrownBy(() -> outcome.items().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void validatesEveryBoundedServerControlledQaProperty() {
        QaAskProperties properties = new QaAskProperties();
        assertThat(properties.getTopK()).isEqualTo(5);
        assertThat(properties.getStaleAfter()).isEqualTo(Duration.ofMinutes(10));
        properties.setTopK(1); assertThat(properties.getTopK()).isEqualTo(1);
        properties.setTopK(10); assertThat(properties.getTopK()).isEqualTo(10);
        assertThatThrownBy(() -> properties.setTopK(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setTopK(11)).isInstanceOf(IllegalArgumentException.class);
        properties.setMinScore(0); assertThat(properties.getMinScore()).isZero();
        properties.setMinScore(1); assertThat(properties.getMinScore()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMinScore(-0.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMinScore(1.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMinScore(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        properties.setMaxQuoteChars(1); assertThat(properties.getMaxQuoteChars()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMaxQuoteChars(0)).isInstanceOf(IllegalArgumentException.class);
        properties.setMaxContextChars(1); assertThat(properties.getMaxContextChars()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMaxContextChars(0)).isInstanceOf(IllegalArgumentException.class);
        properties.setSessionDays(1); assertThat(properties.getSessionDays()).isEqualTo(1);
        properties.setSessionDays(90); assertThat(properties.getSessionDays()).isEqualTo(90);
        assertThatThrownBy(() -> properties.setSessionDays(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setSessionDays(91)).isInstanceOf(IllegalArgumentException.class);
        properties.setSequenceRetries(1); assertThat(properties.getSequenceRetries()).isEqualTo(1);
        properties.setSequenceRetries(5); assertThat(properties.getSequenceRetries()).isEqualTo(5);
        assertThatThrownBy(() -> properties.setSequenceRetries(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setSequenceRetries(6)).isInstanceOf(IllegalArgumentException.class);
        properties.setStaleAfter(Duration.ofMillis(1)); assertThat(properties.getStaleAfter()).isEqualTo(Duration.ofMillis(1));
        assertThatThrownBy(() -> properties.setStaleAfter(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setStaleAfter(Duration.ofMillis(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bindsEveryQaServerLimitToAnEnvironmentVariable() throws IOException {
        String yaml = new String(getClass().getClassLoader().getResourceAsStream("application.yml").readAllBytes(), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        assertThat(yaml).contains("rag:\n  qa:", "top-k: ${RAG_QA_TOP_K:", "min-score: ${RAG_QA_MIN_SCORE:",
                "max-quote-chars: ${RAG_QA_MAX_QUOTE_CHARS:", "max-context-chars: ${RAG_QA_MAX_CONTEXT_CHARS:",
                "session-days: ${RAG_QA_SESSION_DAYS:", "sequence-retries: ${RAG_QA_SEQUENCE_RETRIES:",
                "stale-after: ${RAG_QA_STALE_AFTER:");
    }

    private QaAskCitation citation(int citationNo, long chunkRefId, long documentVersionId) {
        return new QaAskCitation(citationNo, chunkRefId, documentVersionId, " title ", " label ", " section ", " article ", " quote ",
                " https://example.test/law ", new BigDecimal("0.91"));
    }
}
