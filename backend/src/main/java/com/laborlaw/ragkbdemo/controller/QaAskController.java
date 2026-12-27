package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.dto.QaAskRequestDTO;
import com.laborlaw.ragkbdemo.service.QaAskService;
import com.laborlaw.ragkbdemo.vo.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/qa")
public class QaAskController {
 private final QaAskService service;
 public QaAskController(QaAskService service) { this.service=service; }
 @PostMapping("/ask")
 public ResponseEntity<ApiResponse<QaAskResultVO>> ask(@Valid @RequestBody QaAskRequestDTO request, @RequestHeader(value="X-QA-Session-Token",required=false) String token) {
  QaAskResult result = service.ask(new QaAskCommand(request.getSessionId(), request.getClientRequestId(),
    request.getQuestion(), request.getJurisdictionCode() == null ? "CN" : request.getJurisdictionCode(),
    request.getAsOfDate() == null ? LocalDate.now() : request.getAsOfDate(), token,
    request.isSupportsAgentTrace(), request.getContinuation()));
  return ResponseEntity.status(result.status() == QaAnswerStatus.GENERATING ? 202 : 200)
    .body(ApiResponse.success(toVo(result, request.isSupportsAgentTrace())));
 }
 static String failureMessage(QaAskResult result) {
  return QaAskDiagnostic.valueOf(result.diagnosticCode()).publicMessage();
 }

 static QaAskResultVO toVo(QaAskResult result) {
  return toVo(result, false);
 }

 private static QaAskResultVO toVo(QaAskResult result, boolean supportsAgentTrace) {
  // A duplicate may replay an answer originally created by a more capable client.
  if (!supportsAgentTrace && result.agentTrace() != null && result.agentTrace().partial()) {
   return new QaAskResultVO(result.sessionId(), result.sessionToken(), result.answerId(), QaAnswerStatus.INSUFFICIENT.name(),
     new QaAskAnswerVO("现有法律依据不足，暂时无法形成可靠回答。请补充关键信息后重新提问。",
       List.of(), List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER), List.of(), false, null);
  }
  String summary = result.status() == QaAnswerStatus.FAILED ? failureMessage(result) : result.conclusionSummary();
  return new QaAskResultVO(result.sessionId(), result.sessionToken(), result.answerId(), result.status().name(),
    new QaAskAnswerVO(summary, result.actionSteps(), result.evidenceChecklist(), result.cautions(), result.disclaimer()),
    result.citations().stream().map(c -> new QaAskCitationVO(c.citationNo(), c.chunkRefId(),
      c.documentVersionId(), c.sourceTitle(), c.sourceLabel(), c.section(), c.articleNo(), c.quote(),
      c.sourceUrl(), c.relevanceScore())).toList(), result.degraded(), result.diagnosticCode(),
    supportsAgentTrace ? result.agentTrace() : null);
 }
}
