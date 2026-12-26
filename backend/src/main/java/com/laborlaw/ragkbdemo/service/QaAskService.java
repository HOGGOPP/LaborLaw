package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.*;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import org.springframework.dao.DataAccessException;
import com.laborlaw.ragkbdemo.rag.generation.*;
import com.laborlaw.ragkbdemo.rag.retrieval.*;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.List;
import java.util.function.Supplier;

@Service
public class QaAskService {
 private static final String EVIDENCE_RULES = """

   先逐项核对用户的核心问题与编号证据。仅主题相似、仅有施行日期或原则性规定，不能证明具体结论。
   若询问具体数值、地区标准、年份或特定情形，证据必须直接支持相应范围和答案。仅介绍制度、制定权限或建议另行查询均不能代替答案。
   任一核心问题缺少直接依据时，禁止用常识、推测或拼凑引用作答，必须只返回：
   {"conclusionSummary":"INSUFFICIENT","claims":[],"actionSteps":[],"evidenceChecklist":[],"cautions":[]}
   多条证据可以共同回答复合问题。依据充分时，conclusionSummary 要回答各问，逐项给出 CONCLUSION，
   citationNos 填入直接支持该项结论的证据编号，不填法条号或片段 ID。
   """;
 private static final String FAILED_MESSAGE = "The answer could not be completed safely.";
 private final QaAskPreparationService preparationService; private final QaQuestionPolicy policy;
 private final LegalRetrievalService retrievalService; private final EvidenceContextFactory contextFactory;
 private final ChatGenerationGateway chatGateway; private final StructuredLegalAnswerParser parser;
 private final QaAnswerCompletionService completionService; private final QaAskProperties properties;
 public QaAskService(QaAskPreparationService p, QaQuestionPolicy policy, LegalRetrievalService r, EvidenceContextFactory c, ChatGenerationGateway g, StructuredLegalAnswerParser parser, QaAnswerCompletionService completion, QaAskProperties properties) {
  this.preparationService=p; this.policy=policy; this.retrievalService=r; this.contextFactory=c; this.chatGateway=g; this.parser=parser; this.completionService=completion; this.properties=properties;
 }
 // No @Transactional: the called services own short persistence boundaries.
 public QaAskResult ask(QaAskCommand command) {
  QaAskPreparation prep=preparationService.prepare(command);
  if (prep.hasPersistedResult()) {
   if (prep.persistedResult().status() == QaAnswerStatus.FAILED) { QaAskDiagnostic d = QaAskDiagnostic.valueOf(prep.persistedResult().diagnosticCode()); throw new QaAskException(statusFor(d), d.name(), FAILED_MESSAGE, prep.persistedResult()); }
   return prep.persistedResult();
  }
  if (policy.evaluate(prep.redactedQuestion()) == QaQuestionPolicy.Decision.REFUSE) return terminal(prep, () -> completionService.refused(prep,"PROHIBITED_ASSISTANCE"));
  RagRetrievalResult retrieval;
  try { retrieval=retrievalService.retrieve(new RagRetrievalRequest(prep.redactedQuestion(),properties.getTopK(),properties.getMinScore(),command.jurisdictionCode(),command.asOfDate())); }
  catch (RagRetrievalException ex) { throw failure(prep,retrievalDiagnostic(ex.getDiagnosticCode()),503); }
  if (retrieval.degraded()) throw failure(prep,"EMBEDDING_UNAVAILABLE".equals(retrieval.diagnosticCode()) ? QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE : QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE,503);
  if (retrieval.hits().isEmpty()) return terminal(prep, () -> completionService.insufficient(prep));
  EvidenceContext context;
  try { context=contextFactory.create(retrieval.hits()); } catch (IllegalArgumentException ex) { throw failure(prep,QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE,503); }
  if (context.blocks().isEmpty()) return terminal(prep, () -> completionService.insufficient(prep));
  Instant started=Instant.now(); ChatGenerationResponse generated;
  try { generated=chatGateway.generate(new ChatGenerationRequest(prep.promptTemplate() + EVIDENCE_RULES,
    prep.redactedQuestion(),context.blocks().stream().map(EvidenceContext.Block::renderedText).toList(),
    parser.responseSchema(),prep.answerId())); }
  catch (ChatGenerationException ex) { QaAskDiagnostic diagnostic = chatDiagnostic(ex.getDiagnosticCode()); throw failure(prep,diagnostic,chatStatus(diagnostic)); }
  StructuredLegalAnswer answer;
  try { answer=parser.parse(generated.rawText(),context); }
  catch (StructuredLegalAnswerParser.UnsupportedCoreConclusionException ex) {
   return terminal(prep, () -> completionService.insufficient(prep));
  }
  catch (IllegalArgumentException ex) { throw failure(prep,QaAskDiagnostic.ANSWER_STRUCTURE_INVALID,502); }
  try { return completionService.complete(prep,answer,context,generated,Duration.between(started,Instant.now())); }
  catch (DataAccessException | IllegalStateException | ApiOperationException ex) { throw failure(prep,QaAskDiagnostic.QA_PERSISTENCE_FAILED,500); }
 }
 private QaAskException failure(QaAskPreparation prep,QaAskDiagnostic code,int status) {
  QaAskResult result;
  try { result=completionService.fail(prep,code,status); } catch (RuntimeException ignored) { code=QaAskDiagnostic.QA_PERSISTENCE_FAILED; status=500; result=safeResult(prep,code); }
  return new QaAskException(status,code.name(),FAILED_MESSAGE,result);
 }
 private QaAskResult safeResult(QaAskPreparation p,QaAskDiagnostic code) { return new QaAskResult(p.sessionId(),p.issuedSessionToken(),p.answerId(),QaAnswerStatus.FAILED,FAILED_MESSAGE,List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER,List.of(),true,code.name()); }
 private QaAskResult terminal(QaAskPreparation prep, Supplier<QaAskResult> action) {
  try { return action.get(); }
  catch (DataAccessException | IllegalStateException | ApiOperationException ex) { throw failure(prep,QaAskDiagnostic.QA_PERSISTENCE_FAILED,500); }
 }
 private QaAskDiagnostic retrievalDiagnostic(String raw) { return "EMBEDDING_UNAVAILABLE".equals(raw) ? QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE : QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE; }
 private QaAskDiagnostic chatDiagnostic(String raw) { try { return QaAskDiagnostic.valueOf(raw); } catch (RuntimeException ignored) { return QaAskDiagnostic.CHAT_PROTOCOL_ERROR; } }
 private int chatStatus(QaAskDiagnostic diagnostic) { return diagnostic == QaAskDiagnostic.CHAT_PROTOCOL_ERROR ? 502 : 503; }
 private int statusFor(QaAskDiagnostic diagnostic) { return switch (diagnostic) {
  case ANSWER_STRUCTURE_INVALID, CHAT_PROTOCOL_ERROR -> 502;
  case QA_PERSISTENCE_FAILED -> 500;
  default -> 503;
 }; }
}
