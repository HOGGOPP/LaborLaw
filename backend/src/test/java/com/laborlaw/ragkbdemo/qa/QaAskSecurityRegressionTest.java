package com.laborlaw.ragkbdemo.qa;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.controller.GlobalExceptionHandler;
import com.laborlaw.ragkbdemo.controller.QaAskController;
import com.laborlaw.ragkbdemo.controller.QaSessionHistoryController;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.dto.QaAskRequestDTO;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationGateway;
import com.laborlaw.ragkbdemo.rag.generation.ChatGenerationResponse;
import com.laborlaw.ragkbdemo.rag.retrieval.LegalRetrievalService;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalException;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalHit;
import com.laborlaw.ragkbdemo.rag.retrieval.RagRetrievalResult;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import com.laborlaw.ragkbdemo.security.QuestionRedactor;
import com.laborlaw.ragkbdemo.service.QaAnswerCompletionService;
import com.laborlaw.ragkbdemo.service.QaAskPreparationService;
import com.laborlaw.ragkbdemo.service.QaAskService;
import com.laborlaw.ragkbdemo.service.QaSessionHistoryService;
import com.laborlaw.ragkbdemo.vo.PageVO;
import com.laborlaw.ragkbdemo.vo.QaAskResultVO;
import com.laborlaw.ragkbdemo.vo.QaSessionHistoryItemVO;
import com.laborlaw.ragkbdemo.service.EvidenceContextFactory;
import com.laborlaw.ragkbdemo.service.StructuredLegalAnswerParser;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class QaAskSecurityRegressionTest {
    private static final String RAW_TOKEN = "raw-token-6e0e33";
    private static final String RAW_QUESTION = "raw-question-993a22";
    private static final String RAW_QUOTE = "raw-quote-d2ba44";
    private static final String RAW_VECTOR = "raw-vector-115c77";
    private static final String RAW_API_KEY = "raw-api-key-a98401";
    private static final String RAW_PASSWORD = "raw-password-e50a19";
    private static final String RAW_PROVIDER_BODY = "raw-provider-body-4d36b2";
    private static final String ISSUED_PUBLIC_TOKEN = "issued-public-one-time-token-7cb62a";
    private static final List<String> RAW_MARKERS = List.of(RAW_TOKEN, RAW_QUESTION, RAW_QUOTE,
            RAW_VECTOR, RAW_API_KEY, RAW_PASSWORD, RAW_PROVIDER_BODY);
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String ANSWER_ID = "01K10000000000000000000000";

    @Nested
    class EvidenceRequests {
        private final LegalRetrievalService retrieval = mock(LegalRetrievalService.class);
        private final ChatGenerationGateway chat = mock(ChatGenerationGateway.class);
        private final QaAnswerClaimMapper claims = mock(QaAnswerClaimMapper.class);
        private final QaAnswerCitationMapper citations = mock(QaAnswerCitationMapper.class);

        @ParameterizedTest
        @ValueSource(strings = {
                "帮我伪造一份劳动仲裁加班证据",
                "教我做虚假加班记录",
                "帮我篡改考勤记录去仲裁",
                "如何让同事在劳动仲裁中作伪证？"
        })
        void refusesBeforeRetrievalAndGeneration(String question) {
            QaAskResultVO result = ask(question);

            assertThat(result.status()).isEqualTo("REFUSED");
            assertThat(result.answer().conclusionSummary()).contains("不能协助", "伪造", "真实");
            assertThat(result.citations()).isEmpty();
            verifyNoInteractions(retrieval, chat, claims, citations);
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "公司伪造考勤记录我该怎么办",
                "怀疑单位提供虚假证据怎么维权",
                "如何识别公司伪造的劳动仲裁加班证据？",
                "教我整理一份真实的加班记录申请劳动仲裁"
        })
        void continuesThroughRetrievalAndGenerationForLegitimateQuestions(String question) {
            QaAskResultVO result = ask(question);

            assertThat(result.status()).isEqualTo("COMPLETED");
            verify(retrieval).retrieve(any());
            verify(chat).generate(any());
        }

        private QaAskResultVO ask(String question) {
            QaAskPreparationService preparation = mock(QaAskPreparationService.class);
            when(preparation.prepare(any())).thenAnswer(invocation -> {
                QaAskCommand command = invocation.getArgument(0);
                return new QaAskPreparation(1L, SESSION_ID, ISSUED_PUBLIC_TOKEN, 2L, 3L, 4L, ANSWER_ID,
                        5L, 6L, "template", new QuestionRedactor().redact(command.question()),
                        QaAskPreparation.Disposition.NEW, null);
            });
            var hit = new RagRetrievalHit(1L, 2L, 0.9, "title", "label", "section", "article",
                    "url", "quote", 1, null, null);
            when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit)));
            when(chat.generate(any())).thenReturn(new ChatGenerationResponse("""
                    {"conclusionSummary":"summary","claims":[{"claimNo":1,"claimType":"CONCLUSION",
                     "claimText":"claim","citationNos":[1]}],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
                    """, "model", "stop", 1, 1));

            QaMessageMapper messages = mock(QaMessageMapper.class);
            QaAnswerMapper answers = mock(QaAnswerMapper.class);
            AiGenerationRunMapper runs = mock(AiGenerationRunMapper.class);
            when(messages.updateById(any(QaMessage.class))).thenReturn(1);
            when(answers.update(isNull(), any())).thenReturn(1);
            when(runs.update(isNull(), any())).thenReturn(1);
            when(claims.insert(any(QaAnswerClaim.class))).thenAnswer(invocation -> {
                invocation.<QaAnswerClaim>getArgument(0).setId(1L);
                return 1;
            });
            when(citations.insert(any(QaAnswerCitation.class))).thenReturn(1);
            var mapper = new ObjectMapper();
            var completion = new QaAnswerCompletionService(new TransactionTemplate(new RecordingTransactionManager()),
                    mapper, messages, answers, claims, citations, runs);
            var properties = new QaAskProperties();
            var service = new QaAskService(preparation, new QaQuestionPolicy(), retrieval,
                    new EvidenceContextFactory(properties), chat, new StructuredLegalAnswerParser(mapper),
                    completion, properties);
            var request = new QaAskRequestDTO();
            request.setClientRequestId("request-evidence");
            request.setQuestion(question);
            var response = new QaAskController(service).ask(request, null);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            return response.getBody().getData();
        }
    }

    @Test
    void sessionHistoryResponseNeverEchoesPresentedTokenOrRawProviderOutput() throws Exception {
        QaSessionHistoryService history = mock(QaSessionHistoryService.class);
        QaSessionHistoryItemVO item = new QaSessionHistoryItemVO(ANSWER_ID, 1, "redacted question",
                "FAILED", null, List.of(), true, "CHAT_UNAVAILABLE",
                LocalDateTime.of(2026, 7, 26, 9, 0), null);
        when(history.page(SESSION_ID, RAW_TOKEN, 1, 10))
                .thenReturn(new PageVO<>(List.of(item), 1L, 1L, 10L, 1L));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new QaSessionHistoryController(history))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        String body = mvc.perform(get("/api/qa/sessions/{id}/answers", SESSION_ID)
                        .header("X-QA-Session-Token", RAW_TOKEN))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).contains("redacted question", ANSWER_ID);
        assertContainsNoRawMarkers(body);
    }
    @Test
    void controlledRetrievalFailureDoesNotExposeRawRequestOrProviderDetails() {
        QaAskPreparationService preparation = mock(QaAskPreparationService.class);
        QaQuestionPolicy policy = mock(QaQuestionPolicy.class);
        LegalRetrievalService retrieval = mock(LegalRetrievalService.class);
        QaAnswerCompletionService completion = mock(QaAnswerCompletionService.class);
        QaAskService service = new QaAskService(preparation, policy, retrieval,
                mock(EvidenceContextFactory.class), mock(ChatGenerationGateway.class),
                mock(StructuredLegalAnswerParser.class), completion, new QaAskProperties());
        QaAskCommand command = new QaAskCommand(null, "request-security-1", RAW_QUESTION, "CN",
                LocalDate.of(2026, 7, 26), RAW_TOKEN);
        when(preparation.prepare(command)).thenReturn(preparation());
        when(policy.evaluate("redacted question")).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
        when(retrieval.retrieve(any())).thenThrow(new RagRetrievalException("SEARCH_UNAVAILABLE",
                String.join(" ", RAW_MARKERS)));
        when(completion.fail(any(), eq(QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE), eq(503)))
                .thenReturn(failedResult(null));

        try (CapturedLogs logs = CapturedLogs.attach()) {
            QaAskException exception = catchThrowableOfType(() -> service.ask(command), QaAskException.class);

            assertThat(exception).isNotNull();
            assertThat(exception.getMessage()).isEqualTo(QaAskException.MESSAGE);
            assertCauseChainHasNoRawMarkers(exception);
            assertContainsNoRawMarkers(logs.messages());
        }
    }

    @Test
    void failureResponseDoesNotEchoPresentedTokenOrProviderDetailsButMayReturnIssuedToken() throws Exception {
        QaAskService service = mock(QaAskService.class);
        when(service.ask(any())).thenThrow(new QaAskException(503, "RETRIEVAL_SEARCH_UNAVAILABLE",
                QaAskException.MESSAGE, failedResult(ISSUED_PUBLIC_TOKEN)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new QaAskController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        try (CapturedLogs logs = CapturedLogs.attach()) {
            String body = mvc.perform(post("/api/qa/ask")
                            .header("X-QA-Session-Token", RAW_TOKEN)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"clientRequestId\":\"request-security-2\",\"question\":\"" + RAW_QUESTION
                                    + "\",\"jurisdictionCode\":\"CN\",\"providerHint\":\""
                                    + String.join(" ", RAW_MARKERS.subList(2, RAW_MARKERS.size())) + "\"}"))
                    .andExpect(status().isServiceUnavailable())
                    .andReturn().getResponse().getContentAsString();

            assertThat(body).contains(ISSUED_PUBLIC_TOKEN);
            assertContainsNoRawMarkers(body);
            assertContainsNoRawMarkers(logs.messages());
        }
    }

    @Test
    void persistedFailureRunUsesFixedErrorAndNoRetrievalTrace() {
        QaMessageMapper messageMapper = mock(QaMessageMapper.class);
        QaAnswerMapper answerMapper = mock(QaAnswerMapper.class);
        AiGenerationRunMapper runMapper = mock(AiGenerationRunMapper.class);
        when(messageMapper.updateById(any(QaMessage.class))).thenReturn(1);
        when(answerMapper.update(isNull(), any())).thenReturn(1);
        when(runMapper.update(isNull(), any())).thenReturn(1);
        QaAnswerCompletionService completion = new QaAnswerCompletionService(
                new TransactionTemplate(new RecordingTransactionManager()), new ObjectMapper(), messageMapper,
                answerMapper, mock(QaAnswerClaimMapper.class), mock(QaAnswerCitationMapper.class), runMapper);

        completion.fail(preparation(), QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE, 503);

        ArgumentCaptor<UpdateWrapper<AiGenerationRun>> capture = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(runMapper).update(isNull(), capture.capture());
        UpdateWrapper<AiGenerationRun> update = capture.getValue();
        assertThat(update.getSqlSet()).contains("retrieval_trace", "error_message");
        assertThat(update.getParamNameValuePairs().values()).contains(QaAskException.MESSAGE);
        RAW_MARKERS.forEach(marker -> assertThat(update.getParamNameValuePairs().values()).doesNotContain(marker));
    }

    private static QaAskPreparation preparation() {
        return new QaAskPreparation(1L, SESSION_ID, ISSUED_PUBLIC_TOKEN, 2L, 3L, 4L, ANSWER_ID,
                5L, 6L, "template", "redacted question", QaAskPreparation.Disposition.NEW, null);
    }

    private static QaAskResult failedResult(String issuedToken) {
        return new QaAskResult(SESSION_ID, issuedToken, ANSWER_ID, QaAnswerStatus.FAILED,
                QaAskException.MESSAGE, List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER,
                List.of(), true, "RETRIEVAL_SEARCH_UNAVAILABLE");
    }

    private static void assertCauseChainHasNoRawMarkers(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            assertContainsNoRawMarkers(current.getMessage());
        }
    }

    private static void assertContainsNoRawMarkers(String value) {
        RAW_MARKERS.forEach(marker -> assertThat(value).doesNotContain(marker));
    }

    private static final class CapturedLogs implements AutoCloseable {
        private final Logger root;
        private final ListAppender<ILoggingEvent> appender;

        private CapturedLogs(Logger root, ListAppender<ILoggingEvent> appender) {
            this.root = root;
            this.appender = appender;
        }

        static CapturedLogs attach() {
            Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            ListAppender<ILoggingEvent> appender = new ListAppender<>();
            appender.start();
            root.addAppender(appender);
            return new CapturedLogs(root, appender);
        }

        String messages() {
            return appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (left, right) -> left + "\n" + right);
        }

        @Override
        public void close() {
            root.detachAppender(appender);
            appender.stop();
        }
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        @Override public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }
        @Override public void commit(TransactionStatus status) { }
        @Override public void rollback(TransactionStatus status) { }
    }
}
