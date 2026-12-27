package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ContinuationVerifierTest {
    private static final String PARENT_ANSWER_ID = "01K10000000000000000000000";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 27, 12, 0);

    @Mock private QaAnswerMapper answerMapper;
    private AgentTraceCodec traceCodec;
    private ContinuationVerifier verifier;

    @BeforeEach
    void setUp() {
        traceCodec = new AgentTraceCodec(new ObjectMapper());
        verifier = new ContinuationVerifier(answerMapper, traceCodec);
    }

    @Test
    void verifiesPartialCompletedAnswerAndRedactsParamsInToString() {
        QaSession session = activeSession(10L);
        QaAnswer parent = parentAnswer("COMPLETED", traceCodec.encode(doubleWageTrace(true)));
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L)).thenReturn(parent);
        Continuation continuation = new Continuation(
                PARENT_ANSWER_ID,
                "i2",
                Map.of(MissingParam.Key.MONTHLY_WAGE, "12345.67", MissingParam.Key.UNPAID_MONTHS, "3"));

        var verified = verifier.verify(session, continuation, NOW);

        assertThat(verified.parentAnswerInternalId()).isEqualTo(300L);
        assertThat(verified.parentAnswerId()).isEqualTo(PARENT_ANSWER_ID);
        assertThat(verified.itemId()).isEqualTo("i2");
        assertThat(verified.tool()).isEqualTo(ToolRegistry.Tool.CALC_DOUBLE_WAGE);
        assertThat(verified.params()).containsEntry(MissingParam.Key.UNPAID_MONTHS, "3");
        assertThat(verified.toString()).doesNotContain("12345.67").doesNotContain("3");
    }

    @Test
    void verifiesInsufficientAnswerWithMissingParams() {
        QaSession session = activeSession(10L);
        QaAnswer parent = parentAnswer("INSUFFICIENT", traceCodec.encode(deadlineTrace(false)));
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L)).thenReturn(parent);
        Continuation continuation = new Continuation(
                PARENT_ANSWER_ID,
                "i1",
                Map.of(MissingParam.Key.EVENT_DATE, "2026-06-15", MissingParam.Key.APPLICANT, "INDIVIDUAL"));

        var verified = verifier.verify(session, continuation, NOW);

        assertThat(verified.tool()).isEqualTo(ToolRegistry.Tool.CALC_DEADLINE);
    }

    @Test
    void rejectsMissingOrCrossSessionParentAnswerWith403() {
        QaSession session = activeSession(10L);
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L)).thenReturn(null);
        Continuation continuation = new Continuation(
                PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));

        assertThatThrownBy(() -> verifier.verify(session, continuation, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
    }

    @Test
    void rejectsExpiredOrClosedSessionWith403() {
        QaSession expired = activeSession(10L);
        expired.setExpiresAt(NOW);
        Continuation continuation = new Continuation(
                PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));

        assertThatThrownBy(() -> verifier.verify(expired, continuation, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));

        QaSession closed = activeSession(10L);
        closed.setStatus("CLOSED");
        assertThatThrownBy(() -> verifier.verify(closed, continuation, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(403));
    }

    @Test
    void rejectsDisallowedStatusesAndUnusableTraces() {
        QaSession session = activeSession(10L);
        Continuation continuation = new Continuation(
                PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));

        for (String status : List.of("GENERATING", "REFUSED", "FAILED")) {
            when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                    .thenReturn(parentAnswer(status, traceCodec.encode(doubleWageTrace(false))));
            assertThatThrownBy(() -> verifier.verify(session, continuation, NOW))
                    .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                            assertThat(exception.getStatusCode()).isEqualTo(400));
        }

        for (String badTrace : List.of(
                "null",
                "",
                "{bad",
                "{\"version\":99,\"route\":\"AGENT\",\"partial\":true,\"steps\":[],\"items\":[]}")) {
            QaAnswer parent = parentAnswer("COMPLETED", "null".equals(badTrace) ? null : badTrace);
            when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L)).thenReturn(parent);
            assertThatThrownBy(() -> verifier.verify(session, continuation, NOW))
                    .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                            assertThat(exception.getStatusCode()).isEqualTo(400));
        }

        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                .thenReturn(parentAnswer("COMPLETED", traceCodec.encode(doubleWageTrace(false))));
        assertThatThrownBy(() -> verifier.verify(session, continuation, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(400));
    }

    @Test
    void rejectsUnknownItemIdForgedKeysAndConflictingTools() {
        QaSession session = activeSession(10L);
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                .thenReturn(parentAnswer("COMPLETED", traceCodec.encode(doubleWageTrace(true))));

        Continuation wrongItem = new Continuation(
                PARENT_ANSWER_ID, "i1", Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));
        assertThatThrownBy(() -> verifier.verify(session, wrongItem, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(400));

        Continuation forgedKey = new Continuation(
                PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.SERVICE_MONTHS, "12"));
        assertThatThrownBy(() -> verifier.verify(session, forgedKey, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(400));

        AgentTrace conflictingToolTrace = new AgentTrace(
                AgentTrace.Route.AGENT,
                true,
                List.of(),
                List.of(new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_SEVERANCE, MissingParam.Key.MONTHLY_WAGE, true)));
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                .thenReturn(parentAnswer("COMPLETED", traceCodec.encode(conflictingToolTrace)));
        Continuation validKey = new Continuation(
                PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.UNPAID_MONTHS, "3"));
        assertThatThrownBy(() -> verifier.verify(session, validKey, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(400));
    }

    @Test
    void validatesParamFormatsRangesAndNeverLeaksRawValuesInErrors() {
        QaSession session = activeSession(10L);
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                .thenReturn(parentAnswer("COMPLETED", traceCodec.encode(doubleWageTrace(true))));

        for (String badWage : List.of("-1", "100.123", "abc", "1e5")) {
            Continuation c = new Continuation(PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.MONTHLY_WAGE, badWage));
            assertThatThrownBy(() -> verifier.verify(session, c, NOW))
                    .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                        assertThat(exception.getStatusCode()).isEqualTo(400);
                        assertThat(exception.getMessage()).doesNotContain(badWage);
                    });
        }
        for (String badMonths : List.of("0", "12", "-2", "3.5")) {
            Continuation c = new Continuation(PARENT_ANSWER_ID, "i2", Map.of(MissingParam.Key.UNPAID_MONTHS, badMonths));
            assertThatThrownBy(() -> verifier.verify(session, c, NOW))
                    .isInstanceOfSatisfying(ApiOperationException.class, exception -> {
                        assertThat(exception.getStatusCode()).isEqualTo(400);
                        assertThat(exception.getMessage()).doesNotContain(badMonths);
                    });
        }

        AgentTrace dateRangeTrace = new AgentTrace(
                AgentTrace.Route.AGENT,
                false,
                List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.START_DATE, true),
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.END_DATE, true),
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.APPLICANT, true)));
        when(answerMapper.selectByPublicIdAndSessionId(PARENT_ANSWER_ID, 10L))
                .thenReturn(parentAnswer("INSUFFICIENT", traceCodec.encode(dateRangeTrace)));

        Continuation invalidCalendarDate = new Continuation(
                PARENT_ANSWER_ID, "i1", Map.of(MissingParam.Key.START_DATE, "2026-02-30"));
        assertThatThrownBy(() -> verifier.verify(session, invalidCalendarDate, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getMessage()).doesNotContain("2026-02-30"));

        Continuation reversedRange = new Continuation(
                PARENT_ANSWER_ID, "i1", Map.of(
                        MissingParam.Key.START_DATE, "2026-05-10",
                        MissingParam.Key.END_DATE, "2026-05-09"));
        assertThatThrownBy(() -> verifier.verify(session, reversedRange, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(400));

        Continuation badApplicant = new Continuation(
                PARENT_ANSWER_ID, "i1", Map.of(MissingParam.Key.APPLICANT, "SECRET_ROLE"));
        assertThatThrownBy(() -> verifier.verify(session, badApplicant, NOW))
                .isInstanceOfSatisfying(ApiOperationException.class, exception ->
                        assertThat(exception.getMessage()).doesNotContain("SECRET_ROLE"));
    }

    private QaSession activeSession(long id) {
        QaSession session = new QaSession();
        session.setId(id);
        session.setStatus("ACTIVE");
        session.setExpiresAt(NOW.plusDays(1));
        return session;
    }

    private QaAnswer parentAnswer(String status, String agentTrace) {
        QaAnswer answer = new QaAnswer();
        answer.setId(300L);
        answer.setPublicId(PARENT_ANSWER_ID);
        answer.setAnswerStatus(status);
        answer.setAgentTrace(agentTrace);
        return answer;
    }

    private AgentTrace doubleWageTrace(boolean partial) {
        return new AgentTrace(
                AgentTrace.Route.AGENT,
                partial,
                List.of(),
                List.of(
                        new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.MONTHLY_WAGE, true),
                        new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)));
    }

    private AgentTrace deadlineTrace(boolean partial) {
        return new AgentTrace(
                AgentTrace.Route.AGENT,
                partial,
                List.of(),
                List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.EVENT_DATE, true),
                        new MissingParam("i1", ToolRegistry.Tool.CALC_DEADLINE, MissingParam.Key.APPLICANT, true)));
    }
}
