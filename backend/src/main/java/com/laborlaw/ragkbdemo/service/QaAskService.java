package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.domain.qa.*;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import com.laborlaw.ragkbdemo.rag.generation.*;
import com.laborlaw.ragkbdemo.rag.retrieval.*;
import com.laborlaw.ragkbdemo.security.QaQuestionPolicy;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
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
 private final AgenticQaCoordinator agenticCoordinator;
 public QaAskService(QaAskPreparationService p, QaQuestionPolicy policy, LegalRetrievalService r, EvidenceContextFactory c, ChatGenerationGateway g, StructuredLegalAnswerParser parser, QaAnswerCompletionService completion, QaAskProperties properties) {
  this(p, policy, r, c, g, parser, completion, properties, null);
 }
 @Autowired
 public QaAskService(QaAskPreparationService p, QaQuestionPolicy policy, LegalRetrievalService r, EvidenceContextFactory c, ChatGenerationGateway g, StructuredLegalAnswerParser parser, QaAnswerCompletionService completion, QaAskProperties properties, AgenticQaCoordinator agenticCoordinator) {
  this.preparationService=p; this.policy=policy; this.retrievalService=r; this.contextFactory=c; this.chatGateway=g; this.parser=parser; this.completionService=completion; this.properties=properties; this.agenticCoordinator=agenticCoordinator;
 }
 // No @Transactional: the called services own short persistence boundaries.
 public QaAskResult ask(QaAskCommand command) {
  QaAskPreparation prep=preparationService.prepare(command);
  if (prep.hasPersistedResult()) {
   if (prep.persistedResult().status() == QaAnswerStatus.FAILED) { QaAskDiagnostic d = QaAskDiagnostic.valueOf(prep.persistedResult().diagnosticCode()); throw new QaAskException(statusFor(d), d.name(), FAILED_MESSAGE, prep.persistedResult()); }
   return prep.persistedResult();
  }
  if (policy.evaluate(prep.redactedQuestion()) == QaQuestionPolicy.Decision.REFUSE) return terminal(prep, () -> completionService.refused(prep,"PROHIBITED_ASSISTANCE"));
  if (agenticCoordinator != null && agenticCoordinator.isEnabled()) {
   RequestBudget budget = agenticCoordinator.startBudget();
   AgenticQaCoordinator.RouteDecision decision = agenticCoordinator.decide(prep, budget);
   if (decision.route() == AgentTrace.Route.AGENT) {
    return runAgenticPath(command, prep, decision, budget);
   }
   return runFastPath(command, prep, budget, decision.routeElapsedMs());
  }
  return runFastPath(command, prep, null, 0L);
 }
 private QaAskResult runAgenticPath(QaAskCommand command, QaAskPreparation prep,
   AgenticQaCoordinator.RouteDecision decision, RequestBudget budget) {
  AgenticQaCoordinator.ExecutionResult outcome = agenticCoordinator.execute(command, prep, decision, budget);
  return switch (outcome.status()) {
   case REFUSED -> terminal(prep, () -> completionService.refused(prep, "PROHIBITED_ASSISTANCE"));
   case FAILED -> {
    QaAskDiagnostic diagnostic = outcome.diagnostic() == null
      ? QaAskDiagnostic.QA_PERSISTENCE_FAILED : outcome.diagnostic();
    throw failure(prep, diagnostic, statusFor(diagnostic));
   }
   case INSUFFICIENT -> terminal(prep, () -> prep.supportsAgentTrace()
     ? completionService.insufficient(prep, outcome.agentTrace())
     : completionService.insufficient(prep));
   case COMPLETED -> {
    var c = outcome.completion();
    try {
     yield prep.supportsAgentTrace()
       ? completionService.complete(prep, c.answer(), c.evidence(), c.generation(), c.elapsed(), outcome.agentTrace())
       : completionService.complete(prep, c.answer(), c.evidence(), c.generation(), c.elapsed());
    } catch (DataAccessException | IllegalStateException | ApiOperationException ex) {
     throw failure(prep, QaAskDiagnostic.QA_PERSISTENCE_FAILED, 500);
    }
   }
   case GENERATING -> throw failure(prep, QaAskDiagnostic.QA_PERSISTENCE_FAILED, 500);
  };
 }
 private QaAskResult runFastPath(QaAskCommand command, QaAskPreparation prep, RequestBudget budget, long routeElapsedMs) {
  long retrieveStarted = System.nanoTime();
  RagRetrievalResult retrieval;
  RagRetrievalRequest request = new RagRetrievalRequest(prep.redactedQuestion(),properties.getTopK(),properties.getMinScore(),command.jurisdictionCode(),command.asOfDate());
  try { retrieval = budget == null ? retrievalService.retrieve(request) : retrievalService.retrieve(request, budget); }
  catch (RagRetrievalException ex) { throw failure(prep,retrievalDiagnostic(ex.getDiagnosticCode()),503); }
  long retrieveMs = elapsedMillis(retrieveStarted);
  if (retrieval.degraded()) throw failure(prep,"EMBEDDING_UNAVAILABLE".equals(retrieval.diagnosticCode()) ? QaAskDiagnostic.RETRIEVAL_EMBEDDING_UNAVAILABLE : QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE,503);
  if (retrieval.hits().isEmpty()) {
   return terminal(prep, () -> budget != null && prep.supportsAgentTrace()
     ? completionService.insufficient(prep, fastPathTrace(routeElapsedMs, 0, retrieveMs, 0L, AgentTrace.ItemStatus.INSUFFICIENT, List.of()))
     : completionService.insufficient(prep));
  }
  EvidenceContext context;
  try { context=contextFactory.create(retrieval.hits()); } catch (IllegalArgumentException ex) { throw failure(prep,QaAskDiagnostic.RETRIEVAL_SEARCH_UNAVAILABLE,503); }
  if (context.blocks().isEmpty()) {
   return terminal(prep, () -> budget != null && prep.supportsAgentTrace()
     ? completionService.insufficient(prep, fastPathTrace(routeElapsedMs, 0, retrieveMs, 0L, AgentTrace.ItemStatus.INSUFFICIENT, List.of()))
     : completionService.insufficient(prep));
  }
  Instant started=Instant.now(); long generateStarted = System.nanoTime(); ChatGenerationResponse generated;
  ChatGenerationRequest chatRequest = new ChatGenerationRequest(prep.promptTemplate() + EVIDENCE_RULES,
    prep.redactedQuestion(),context.blocks().stream().map(EvidenceContext.Block::renderedText).toList(),
    parser.responseSchema(),prep.answerId());
  try { generated = budget == null ? chatGateway.generate(chatRequest) : chatGateway.generate(chatRequest, budget); }
  catch (ChatGenerationException ex) { QaAskDiagnostic diagnostic = chatDiagnostic(ex.getDiagnosticCode()); throw failure(prep,diagnostic,chatStatus(diagnostic)); }
  long generateMs = elapsedMillis(generateStarted);
  StructuredLegalAnswer answer;
  try { answer=parser.parse(generated.rawText(),context); }
  catch (StructuredLegalAnswerParser.UnsupportedCoreConclusionException ex) {
   return terminal(prep, () -> budget != null && prep.supportsAgentTrace()
     ? completionService.insufficient(prep, fastPathTrace(routeElapsedMs, retrieval.hits().size(), retrieveMs, generateMs, AgentTrace.ItemStatus.INSUFFICIENT, List.of()))
     : completionService.insufficient(prep));
  }
  catch (IllegalArgumentException ex) { throw failure(prep,QaAskDiagnostic.ANSWER_STRUCTURE_INVALID,502); }
  try {
   if (budget != null && prep.supportsAgentTrace()) {
    AgentTrace trace = fastPathTrace(routeElapsedMs, retrieval.hits().size(), retrieveMs, generateMs,
      AgentTrace.ItemStatus.ANSWERED, collectPublicCitationNos(answer, context));
    return completionService.complete(prep,answer,context,generated,Duration.between(started,Instant.now()), trace);
   }
   return completionService.complete(prep,answer,context,generated,Duration.between(started,Instant.now()));
  }
  catch (DataAccessException | IllegalStateException | ApiOperationException ex) { throw failure(prep,QaAskDiagnostic.QA_PERSISTENCE_FAILED,500); }
 }
 private AgentTrace fastPathTrace(long routeMs, int hitCount, long retrieveMs, long generateMs,
   AgentTrace.ItemStatus itemStatus, List<Integer> citationNos) {
  List<AgentTrace.Step> steps = generateMs > 0
    ? List.of(
        new AgentTrace.Step(AgentTrace.StepType.ROUTE, null, null, null, routeMs),
        new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, hitCount, retrieveMs),
        new AgentTrace.Step(AgentTrace.StepType.GENERATE, "i1", null, null, generateMs))
    : List.of(
        new AgentTrace.Step(AgentTrace.StepType.ROUTE, null, null, null, routeMs),
        new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, hitCount, retrieveMs));
  return new AgentTrace(AgentTrace.Route.FAST_PATH, false, steps,
    List.of(new AgentTrace.Item("i1", itemStatus, citationNos)), List.of());
 }
 private List<Integer> collectPublicCitationNos(StructuredLegalAnswer answer, EvidenceContext context) {
  Map<String, Integer> lookup = new LinkedHashMap<>();
  for (EvidenceContext.Block block : context.blocks()) {
   lookup.putIfAbsent(block.hit().chunkRefId() + ":" + block.hit().documentVersionId(), block.citationNo());
  }
  Set<Integer> nos = new TreeSet<>();
  for (StructuredLegalAnswer.Claim claim : answer.claims()) {
   for (RagRetrievalHit hit : claim.citations()) {
    Integer no = lookup.get(hit.chunkRefId() + ":" + hit.documentVersionId());
    if (no != null) nos.add(no);
   }
  }
  return List.copyOf(nos);
 }
 private static long elapsedMillis(long startNanos) {
  return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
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
