package com.laborlaw.ragkbdemo.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import com.laborlaw.ragkbdemo.security.QaSessionAccessVerifier;
import com.laborlaw.ragkbdemo.vo.PageVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryItemVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QaSessionHistoryServiceTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String RAW_TOKEN = "raw-session-token";
    @Mock private QaSessionMapper sessionMapper;
    @Mock private QaMessageMapper messageMapper;
    @Mock private QaAnswerMapper answerMapper;
    @Mock private QaAnswerClaimMapper claimMapper;
    @Mock private QaAnswerCitationMapper citationMapper;
    @Mock private AiGenerationRunMapper runMapper;
    @Mock private QaSessionAccessVerifier verifier;
    private QaSessionHistoryService service;

    @BeforeEach
    void setUp() {
        service = new QaSessionHistoryService(sessionMapper, messageMapper, answerMapper,
                claimMapper, citationMapper, runMapper, verifier, new ObjectMapper());
    }

    @Test
    void pagesOnlyAnswersWhoseQuestionBelongsToValidatedSession() {
        when(sessionMapper.selectOne(any())).thenReturn(session(10L));
        when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(question(201L, 10L, 3, "redacted question")));
        when(answerMapper.selectList(any())).thenReturn(List.of(answer(101L, 201L, "ANSWER_PUBLIC_ID", "COMPLETED")));
        when(claimMapper.selectList(any())).thenReturn(List.of(claim(301L, 101L)));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(301L, 1), citation(999L, 9)));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        assertThat(page.getRecords()).extracting(QaSessionHistoryItemVO::answerId)
                .containsExactly("ANSWER_PUBLIC_ID");
        QaSessionHistoryItemVO item = page.getRecords().get(0);
        assertThat(item.question()).isEqualTo("redacted question");
        assertThat(item.answer().actionSteps()).containsExactly("step one");
        assertThat(item.citations()).extracting(c -> c.citationNo()).containsExactly(1);
        assertThat(item.citations().get(0)).hasNoNullFieldsOrProperties();
        assertThat(item.createdAt()).isEqualTo(LocalDateTime.of(2026, 7, 26, 9, 0));
        verify(verifier).verify(any(QaSession.class), eq(RAW_TOKEN), any());
        ArgumentCaptor<QueryWrapper<QaMessage>> messages = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(messageMapper).selectPage(any(), messages.capture());
        assertThat(messages.getValue().getSqlSegment()).contains("session_id", "role", "seq_no");
    }

    @Test
    void preservesDescendingQuestionSequenceAndReturnsImmutableLists() {
        when(sessionMapper.selectOne(any())).thenReturn(session(10L));
        when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(
                question(202L, 10L, 5, "new redacted question"),
                question(201L, 10L, 3, "old redacted question")));
        when(answerMapper.selectList(any())).thenReturn(List.of(
                answer(102L, 202L, "ANSWER_NEW", "GENERATING"),
                answer(101L, 201L, "ANSWER_OLD", "FAILED")));
        when(claimMapper.selectList(any())).thenReturn(List.of());
        when(runMapper.selectList(any())).thenReturn(List.of(failedRun(101L, "CHAT_TIMEOUT")));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        assertThat(page.getRecords()).extracting(QaSessionHistoryItemVO::sequenceNo).containsExactly(5, 3);
        assertThat(page.getRecords().get(0).degraded()).isFalse();
        assertThat(page.getRecords().get(1).degraded()).isTrue();
        assertThat(page.getRecords().get(1).diagnosticCode()).isEqualTo("CHAT_TIMEOUT");
        assertThatThrownBy(() -> page.getRecords().add(page.getRecords().get(0)))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> page.getRecords().get(0).citations().add(null))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void bindsEveryHistoryLookupToTheValidatedSessionAndExcludesOtherSessionRows() {
        QaSession validated = session(10L);
        QaSession other = session(20L);
        other.setPublicId("SESSION_B");
        QaMessage ownQuestion = question(201L, 10L, 3, "session A redacted question");
        QaMessage otherQuestion = question(202L, 20L, 7, "session B redacted question");
        when(sessionMapper.selectOne(any())).thenReturn(validated);
        when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(ownQuestion));
        when(answerMapper.selectList(any())).thenReturn(List.of(
                answer(101L, ownQuestion.getId(), "ANSWER_A", "COMPLETED"),
                answer(102L, otherQuestion.getId(), "ANSWER_B", "COMPLETED")));
        when(claimMapper.selectList(any())).thenReturn(List.of(
                claim(301L, 101L), claim(302L, 102L)));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(301L, 1), citation(302L, 2)));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        assertThat(page.getRecords()).extracting(QaSessionHistoryItemVO::answerId).containsExactly("ANSWER_A");
        assertThat(page.getRecords().get(0).question()).isEqualTo("session A redacted question");
        assertThat(page.getRecords().get(0).citations()).extracting(c -> c.citationNo()).containsExactly(1);
        ArgumentCaptor<QueryWrapper<QaMessage>> messageQuery = ArgumentCaptor.forClass(QueryWrapper.class);
        ArgumentCaptor<QueryWrapper<QaAnswer>> answerQuery = ArgumentCaptor.forClass(QueryWrapper.class);
        ArgumentCaptor<QueryWrapper<QaAnswerClaim>> claimQuery = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(messageMapper).selectPage(any(), messageQuery.capture());
        verify(answerMapper).selectList(answerQuery.capture());
        verify(claimMapper).selectList(claimQuery.capture());
        messageQuery.getValue().getSqlSegment();
        answerQuery.getValue().getSqlSegment();
        claimQuery.getValue().getSqlSegment();
        assertThat(messageQuery.getValue().getParamNameValuePairs().values()).contains(10L).doesNotContain(20L);
        assertThat(answerQuery.getValue().getParamNameValuePairs().values()).contains(201L).doesNotContain(202L);
        assertThat(claimQuery.getValue().getParamNameValuePairs().values()).contains(101L).doesNotContain(102L);
    }
    @Test
    void rejectsPageSizesAboveThePublicHundredRowCap() {
        assertThatThrownBy(() -> service.page(SESSION_ID, RAW_TOKEN, 1, 101))
                .isInstanceOf(ApiOperationException.class)
                .hasMessage("Page parameters are invalid");
    }

    @Test
    void restoresValidAgentTraceAndOmitsSensitiveFieldsFromHistoryVoJson() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        AgentTrace trace = new AgentTrace(
                AgentTrace.Route.AGENT,
                true,
                List.of(new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 2, 10L)),
                List.of(
                        new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
                        new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
                List.of(new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)));
        QaAnswer answer = answer(101L, 201L, "ANSWER_TRACE", "COMPLETED");
        answer.setAgentTrace(new AgentTraceCodec(mapper).encode(trace));
        when(sessionMapper.selectOne(any())).thenReturn(session(10L));
        when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(question(201L, 10L, 1, "redacted")));
        when(answerMapper.selectList(any())).thenReturn(List.of(answer));
        when(claimMapper.selectList(any())).thenReturn(List.of(claim(301L, 101L)));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(301L, 1)));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        QaSessionHistoryItemVO item = page.getRecords().get(0);
        assertThat(item.agentTrace()).isEqualTo(trace);
        String json = mapper.writeValueAsString(item);
        assertThat(json)
                .contains("\"agent_trace\"")
                .contains("\"missing_params\"")
                .doesNotContain("sessionToken")
                .doesNotContain("chunkRefId")
                .doesNotContain("documentVersionId")
                .doesNotContain("continuation");
    }

    @Test
    void degradesCorruptUnknownVersionAndMismatchedCitationTracesToNullInHistory() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        QaAnswer unknownVersion = answer(101L, 201L, "ANSWER_V99", "COMPLETED");
        unknownVersion.setAgentTrace("{\"version\":99,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[]}");
        QaAnswer corrupt = answer(102L, 202L, "ANSWER_BAD", "COMPLETED");
        corrupt.setAgentTrace("{not-valid-json");
        QaAnswer mismatchedCitation = answer(103L, 203L, "ANSWER_CITE", "COMPLETED");
        mismatchedCitation.setAgentTrace(
                "{\"version\":1,\"route\":\"AGENT\",\"partial\":false,\"steps\":[],\"items\":[{\"item_id\":\"i1\",\"status\":\"ANSWERED\",\"citation_nos\":[99]}]}");
        when(sessionMapper.selectOne(any())).thenReturn(session(10L));
        when(messageMapper.selectPage(any(), any())).thenReturn(pageOf(
                question(201L, 10L, 3, "q3"),
                question(202L, 10L, 2, "q2"),
                question(203L, 10L, 1, "q1")));
        when(answerMapper.selectList(any())).thenReturn(List.of(unknownVersion, corrupt, mismatchedCitation));
        when(claimMapper.selectList(any())).thenReturn(List.of(claim(303L, 103L)));
        when(citationMapper.selectList(any())).thenReturn(List.of(citation(303L, 1)));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        assertThat(page.getRecords()).hasSize(3);
        assertThat(page.getRecords()).allSatisfy(item -> assertThat(item.agentTrace()).isNull());
        assertThat(mapper.writeValueAsString(page.getRecords().get(0))).doesNotContain("agent_trace");
    }

    @Test
    void returnsAnEmptyImmutablePageWhenTheValidatedSessionHasNoQuestions() {
        when(sessionMapper.selectOne(any())).thenReturn(session(10L));
        when(messageMapper.selectPage(any(), any())).thenReturn(new Page<QaMessage>(1, 10, 0));

        PageVO<QaSessionHistoryItemVO> page = service.page(SESSION_ID, RAW_TOKEN, 1, 10);

        assertThat(page.getRecords()).isEmpty();
        assertThat(page.getTotal()).isZero();
        assertThat(page.getPages()).isZero();
        assertThatThrownBy(() -> page.getRecords().add(null)).isInstanceOf(UnsupportedOperationException.class);
    }

    private QaSession session(long id) {
        QaSession session = new QaSession();
        session.setId(id);
        session.setPublicId(SESSION_ID);
        return session;
    }

    private Page<QaMessage> pageOf(QaMessage... messages) {
        Page<QaMessage> page = new Page<>(1, 10, messages.length);
        page.setRecords(List.of(messages));
        return page;
    }

    private QaMessage question(long id, long sessionId, int sequence, String redacted) {
        QaMessage question = new QaMessage();
        question.setId(id);
        question.setSessionId(sessionId);
        question.setSeqNo(sequence);
        question.setRole("USER");
        question.setContentRedacted(redacted);
        question.setCreatedAt(LocalDateTime.of(2026, 7, 26, 9, 0));
        return question;
    }

    private QaAnswer answer(long id, long questionId, String publicId, String status) {
        QaAnswer answer = new QaAnswer();
        answer.setId(id);
        answer.setQuestionMessageId(questionId);
        answer.setPublicId(publicId);
        answer.setAnswerStatus(status);
        answer.setConclusionSummary("summary");
        answer.setActionSteps("[\"step one\"]");
        answer.setEvidenceChecklist("[\"evidence\"]");
        answer.setCautions("[\"caution\"]");
        answer.setDisclaimerText("disclaimer");
        answer.setRefusalCode("SAFE_REFUSAL");
        answer.setCompletedAt(LocalDateTime.of(2026, 7, 26, 9, 1));
        return answer;
    }

    private AiGenerationRun failedRun(long answerId, String diagnosticCode) {
        AiGenerationRun run = new AiGenerationRun();
        run.setAnswerId(answerId);
        run.setStatus("FAILED");
        run.setErrorCode(diagnosticCode);
        return run;
    }
    private QaAnswerClaim claim(long id, long answerId) {
        QaAnswerClaim claim = new QaAnswerClaim();
        claim.setId(id);
        claim.setAnswerId(answerId);
        return claim;
    }

    private QaAnswerCitation citation(long claimId, int number) {
        QaAnswerCitation citation = new QaAnswerCitation();
        citation.setClaimId(claimId);
        citation.setCitationNo(number);
        citation.setChunkRefId(11L);
        citation.setDocumentVersionId(22L);
        citation.setSourceTitleSnapshot("source");
        citation.setSourceLabelSnapshot("label");
        citation.setSectionSnapshot("section");
        citation.setArticleNoSnapshot("article");
        citation.setQuoteSnapshot("quote");
        citation.setSourceUrlSnapshot("https://example.test/law");
        citation.setRelevanceScore(new BigDecimal("0.9"));
        return citation;
    }
}