package com.laborlaw.ragkbdemo.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.*;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.rag.generation.*;
import com.laborlaw.ragkbdemo.rag.retrieval.*;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.LocalDate;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QaAskServiceTest {
 @Mock QaAskPreparationService preparation; @Mock QaQuestionPolicy policy; @Mock LegalRetrievalService retrieval; @Mock EvidenceContextFactory contextFactory; @Mock ChatGenerationGateway chat; @Mock StructuredLegalAnswerParser parser; @Mock QaAnswerCompletionService completion;
 QaAskProperties properties=new QaAskProperties(); QaAskService service; QaAskCommand command=new QaAskCommand(null,"request-1","sensitive question","CN",LocalDate.now(),"raw-token");
 @BeforeEach void setup(){ MockitoAnnotations.openMocks(this); service=new QaAskService(preparation,policy,retrieval,contextFactory,chat,parser,completion,properties); when(parser.responseSchema()).thenReturn("{}"); when(preparation.prepare(any())).thenReturn(prep(QaAskPreparation.Disposition.NEW,null)); }
 @Test void entryPointHasNoTransaction() throws Exception { assertThat(QaAskService.class.getMethod("ask",QaAskCommand.class).getAnnotation(Transactional.class)).isNull(); }
 @Test void terminalAndGeneratingDuplicatesReturnWithoutExternalCalls(){ QaAskResult terminal=result(QaAnswerStatus.COMPLETED,false,null); when(preparation.prepare(any())).thenReturn(prep(QaAskPreparation.Disposition.TERMINAL,terminal)); assertThat(service.ask(command)).isSameAs(terminal); when(preparation.prepare(any())).thenReturn(prep(QaAskPreparation.Disposition.GENERATING,result(QaAnswerStatus.GENERATING,false,null))); service.ask(command); verifyNoInteractions(policy,retrieval,chat); }
 @Test void refusalAndEmptyEvidenceSkipExternalChat(){ when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.REFUSE); when(completion.refused(any(),anyString())).thenReturn(result(QaAnswerStatus.REFUSED,false,null)); assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.REFUSED); verifyNoInteractions(retrieval,chat); reset(policy,retrieval,chat,completion); when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE); when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of())); when(completion.insufficient(any())).thenReturn(result(QaAnswerStatus.INSUFFICIENT,false,null)); assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.INSUFFICIENT); verifyNoInteractions(chat); }
 @Test void degradedAndRetrievalFailuresBecomeSafe503(){ when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE); when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.degraded("EMBEDDING_UNAVAILABLE")); when(completion.fail(any(),eq(QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE),eq(503))).thenReturn(result(QaAnswerStatus.FAILED,true,"RETRIEVAL_EMBEDDING_UNAVAILABLE")); QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class); assertThat(ex.getStatusCode()).isEqualTo(503); assertThat(ex.getCause()).isNull(); reset(retrieval,completion); when(retrieval.retrieve(any())).thenThrow(new RagRetrievalException("SEARCH_UNAVAILABLE","provider body sensitive")); when(completion.fail(any(),eq(QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE),eq(503))).thenReturn(result(QaAnswerStatus.FAILED,true,"RETRIEVAL_SEARCH_UNAVAILABLE")); assertThat(catchThrowableOfType(()->service.ask(command),QaAskException.class).getStatusCode()).isEqualTo(503); }
 @Test void acceptedEvidenceCallsChatOutsideTransactionAndCompletes(){ when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE); RagRetrievalHit hit=hit(); when(retrieval.retrieve(any())).thenAnswer(x->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse(); return RagRetrievalResult.success(List.of(hit));}); EvidenceContext context=new EvidenceContext(List.of(new EvidenceContext.Block(1,hit,"[1] trusted context"))); when(contextFactory.create(any())).thenReturn(context); when(chat.generate(any())).thenAnswer(x->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse(); return new ChatGenerationResponse("{}","model","stop",1,1);}); StructuredLegalAnswer answer=new StructuredLegalAnswer("answer",List.of(new StructuredLegalAnswer.Claim(1,StructuredLegalAnswer.ClaimType.CONCLUSION,"claim",List.of(hit))),List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER); when(parser.parse("{}",context)).thenReturn(answer); when(completion.complete(any(),same(answer),same(context),any(),any())).thenReturn(result(QaAnswerStatus.COMPLETED,false,null)); assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.COMPLETED); verify(chat,times(1)).generate(argThat(r->r.contextBlocks().get(0).startsWith("[1]"))); }
 @Test void invalidStructureAndChatMatrixAreSafe(){ when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE); EvidenceContext c=context(); when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit()))); when(contextFactory.create(any())).thenReturn(c); when(chat.generate(any())).thenReturn(new ChatGenerationResponse("bad","m","stop",0,0)); when(parser.parse(anyString(),same(c))).thenThrow(new IllegalArgumentException("provider body")); when(completion.fail(any(),eq(QaAskDiagnostic.ANSWER_STRUCTURE_INVALID),eq(502))).thenReturn(result(QaAnswerStatus.FAILED,true,"ANSWER_STRUCTURE_INVALID")); assertThat(catchThrowableOfType(()->service.ask(command),QaAskException.class).getStatusCode()).isEqualTo(502); reset(chat,parser,completion); when(parser.responseSchema()).thenReturn("{}"); when(chat.generate(any())).thenThrow(new ChatGenerationException("CHAT_EMPTY_RESPONSE","provider body")); when(completion.fail(any(),eq(QaAskDiagnostic.CHAT_PROTOCOL_ERROR),eq(502))).thenReturn(result(QaAnswerStatus.FAILED,true,"CHAT_PROTOCOL_ERROR")); assertThat(catchThrowableOfType(()->service.ask(command),QaAskException.class).getStatusCode()).isEqualTo(502); }

 @ParameterizedTest
 @ValueSource(strings = {
  "{\"conclusionSummary\":\"answer\",\"claims\":[],\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}",
  "{\"conclusionSummary\":\"answer\",\"claims\":[{\"claimNo\":1,\"claimType\":\"PROCEDURE\",\"claimText\":\"step\",\"citationNos\":[1]}],\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}",
  "{\"conclusionSummary\":\"answer\",\"claims\":[{\"claimNo\":1,\"claimType\":\"CONCLUSION\",\"claimText\":\"claim\",\"citationNos\":[]}],\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}"
 })
 void unsupportedCoreAnswerCompletesAsInsufficientWithoutSecondChat(String raw) {
  StructuredLegalAnswerParser realParser=new StructuredLegalAnswerParser(new ObjectMapper());
  service=new QaAskService(preparation,policy,retrieval,contextFactory,chat,realParser,completion,properties);
  EvidenceContext c=context();
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit())));
  when(contextFactory.create(any())).thenReturn(c);
  when(chat.generate(any())).thenReturn(new ChatGenerationResponse(raw,"m","stop",0,0));
  when(completion.insufficient(any())).thenReturn(result(QaAnswerStatus.INSUFFICIENT,false,null));
  assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
  verify(chat,times(1)).generate(any());
  verify(completion).insufficient(any());
  verify(completion,never()).fail(any(),any(),anyInt());
 }
 @Test void promptsForDirectSupportAndMapsExplicitAbstentionWithoutPersistingACitation() {
  var realParser = new StructuredLegalAnswerParser(new ObjectMapper());
  service = new QaAskService(preparation, policy, retrieval, contextFactory, chat, realParser, completion, properties);
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit())));
  when(contextFactory.create(any())).thenReturn(context());
  String abstain = """
    {"conclusionSummary":"INSUFFICIENT","claims":[],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
    """;
  when(chat.generate(any())).thenReturn(new ChatGenerationResponse(abstain,"m","stop",0,0));
  when(completion.insufficient(any())).thenReturn(result(QaAnswerStatus.INSUFFICIENT,false,null));
  assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.INSUFFICIENT);
  var sent = ArgumentCaptor.forClass(ChatGenerationRequest.class);
  verify(chat).generate(sent.capture());
  assertThat(sent.getValue().systemPrompt()).contains("prompt", "INSUFFICIENT", "原则性规定",
          "具体数值", "地区", "CONCLUSION", "citationNos");
  verify(completion,never()).complete(any(),any(),any(),any(),any());
 }

 @Test void citedConclusionCompletesWithTheRealParser() {
  StructuredLegalAnswerParser realParser=new StructuredLegalAnswerParser(new ObjectMapper());
  service=new QaAskService(preparation,policy,retrieval,contextFactory,chat,realParser,completion,properties);
  EvidenceContext c=context();
  String raw="{\"conclusionSummary\":\"answer\",\"claims\":[{\"claimNo\":1,\"claimType\":\"CONCLUSION\",\"claimText\":\"claim\",\"citationNos\":[1]}],\"actionSteps\":[],\"evidenceChecklist\":[],\"cautions\":[]}";
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit())));
  when(contextFactory.create(any())).thenReturn(c);
  when(chat.generate(any())).thenReturn(new ChatGenerationResponse(raw,"m","stop",0,0));
  when(completion.complete(any(),any(),same(c),any(),any())).thenReturn(result(QaAnswerStatus.COMPLETED,false,null));
  assertThat(service.ask(command).status()).isEqualTo(QaAnswerStatus.COMPLETED);
  verify(chat,times(1)).generate(any());
  verify(completion).complete(any(),argThat(a->a.claims().get(0).citations().size()==1),same(c),any(),any());
 }
 @Test void insufficientPersistenceFailureUsesTheExistingTerminalFailureHelper() {
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit())));
  when(contextFactory.create(any())).thenReturn(context());
  when(chat.generate(any())).thenReturn(new ChatGenerationResponse("{}","m","stop",0,0));
  when(parser.parse(anyString(),any())).thenThrow(new StructuredLegalAnswerParser.UnsupportedCoreConclusionException());
  when(completion.insufficient(any())).thenThrow(new IllegalStateException("db secret"));
  when(completion.fail(any(),eq(QaAskDiagnostic.QA_PERSISTENCE_FAILED),eq(500))).thenReturn(result(QaAnswerStatus.FAILED,true,"QA_PERSISTENCE_FAILED"));
  QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class);
  assertThat(ex.getStatusCode()).isEqualTo(500);
  assertThat(ex.getDiagnosticCode()).isEqualTo("QA_PERSISTENCE_FAILED");
  verify(chat,times(1)).generate(any());
 }
 @ParameterizedTest
 @CsvSource({
  "CHAT_CONFIGURATION_ERROR,503", "CHAT_TIMEOUT,503", "CHAT_RATE_LIMITED,503",
  "CHAT_UNAVAILABLE,503", "CHAT_PROTOCOL_ERROR,502"
 })
 void mapsEveryChatFailureToItsSafeHttpContract(String diagnostic,int httpStatus) {
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE);
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit())));
  when(contextFactory.create(any())).thenReturn(context());
  when(chat.generate(any())).thenThrow(new ChatGenerationException(diagnostic,"unsafe provider body"));
  QaAskDiagnostic expected=QaAskDiagnostic.valueOf(diagnostic);
  when(completion.fail(any(),eq(expected),eq(httpStatus))).thenReturn(result(QaAnswerStatus.FAILED,true,diagnostic));
  QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class);
  assertThat(ex.getStatusCode()).isEqualTo(httpStatus);
  assertThat(ex.getCause()).isNull();
 }
 @ParameterizedTest
 @CsvSource({
  "CHAT_CONFIGURATION_ERROR,503", "CHAT_TIMEOUT,503", "CHAT_RATE_LIMITED,503",
  "CHAT_UNAVAILABLE,503", "CHAT_PROTOCOL_ERROR,502", "ANSWER_STRUCTURE_INVALID,502",
  "RETRIEVAL_EMBEDDING_UNAVAILABLE,503", "RETRIEVAL_SEARCH_UNAVAILABLE,503",
  "QA_GENERATION_STALE,503", "QA_PERSISTENCE_FAILED,500"
 })
 void replaysPersistedFailuresWithHttpStatusAndNoExternalCalls(String diagnostic,int httpStatus) {
  QaAskResult failed=result(QaAnswerStatus.FAILED,true,diagnostic);
  when(preparation.prepare(any())).thenReturn(prep(QaAskPreparation.Disposition.TERMINAL,failed));
  QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class);
  assertThat(ex.getStatusCode()).isEqualTo(httpStatus);
  assertThat(ex.getResult()).isSameAs(failed);
  verifyNoInteractions(policy,retrieval,contextFactory,chat,completion);
 }
 @Test void completionPersistenceFailureAttemptsTerminalFailureOnce() {
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.CONTINUE); EvidenceContext c=context();
  when(retrieval.retrieve(any())).thenReturn(RagRetrievalResult.success(List.of(hit()))); when(contextFactory.create(any())).thenReturn(c);
  when(chat.generate(any())).thenReturn(new ChatGenerationResponse("{}","m","stop",0,0)); StructuredLegalAnswer a=new StructuredLegalAnswer("a",List.of(new StructuredLegalAnswer.Claim(1,StructuredLegalAnswer.ClaimType.CONCLUSION,"claim",List.of(hit()))),List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER); when(parser.parse("{}",c)).thenReturn(a);
  when(completion.complete(any(),any(),any(),any(),any())).thenThrow(new IllegalStateException("db secret")); when(completion.fail(any(),eq(QaAskDiagnostic.QA_PERSISTENCE_FAILED),eq(500))).thenReturn(result(QaAnswerStatus.FAILED,true,"QA_PERSISTENCE_FAILED"));
  QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class); assertThat(ex.getStatusCode()).isEqualTo(500); assertThat(ex.getCause()).isNull(); verify(completion).fail(any(),eq(QaAskDiagnostic.QA_PERSISTENCE_FAILED),eq(500));
 }
 @Test void failedPersistenceFallbackIsCauseFree() {
  when(policy.evaluate(anyString())).thenReturn(QaQuestionPolicy.Decision.REFUSE); when(completion.refused(any(),anyString())).thenThrow(new IllegalStateException("token provider-body")); when(completion.fail(any(),eq(QaAskDiagnostic.QA_PERSISTENCE_FAILED),eq(500))).thenThrow(new IllegalStateException("vector"));
  QaAskException ex=catchThrowableOfType(()->service.ask(command),QaAskException.class); assertThat(ex.getStatusCode()).isEqualTo(500); assertThat(ex.getCause()).isNull(); assertThat(ex.getMessage()).doesNotContain("token","provider-body","vector"); verify(completion,times(1)).fail(any(),eq(QaAskDiagnostic.QA_PERSISTENCE_FAILED),eq(500));
 }
 private QaAskPreparation prep(QaAskPreparation.Disposition d,QaAskResult stored){ return new QaAskPreparation(1,"0123456789ABCDEFGHJKMNPQRS",null,2,3,4,"0123456789ABCDEFGHJKMNPQRS",5,6,"prompt","safe question",d,stored); }
 private QaAskResult result(QaAnswerStatus s,boolean degraded,String diagnostic){ return new QaAskResult("0123456789ABCDEFGHJKMNPQRS",null,"0123456789ABCDEFGHJKMNPQRS",s,"answer",List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER,List.of(),degraded,diagnostic); }
 private RagRetrievalHit hit(){return new RagRetrievalHit(1L,2L,.9,"title","label","section","article","url","quote",1,null,null);}
 private EvidenceContext context(){RagRetrievalHit h=hit();return new EvidenceContext(List.of(new EvidenceContext.Block(1,h,"[1] trusted context")));}
}
