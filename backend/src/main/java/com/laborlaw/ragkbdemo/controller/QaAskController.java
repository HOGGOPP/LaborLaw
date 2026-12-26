package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskDiagnostic;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.dto.QaAskRequestDTO;
import com.laborlaw.ragkbdemo.service.QaAskService;
import com.laborlaw.ragkbdemo.vo.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/qa")
public class QaAskController {
 private final QaAskService service;
 public QaAskController(QaAskService service) { this.service=service; }
 @PostMapping("/ask")
 public ResponseEntity<ApiResponse<QaAskResultVO>> ask(@Valid @RequestBody QaAskRequestDTO request, @RequestHeader(value="X-QA-Session-Token",required=false) String token) {
  QaAskResult result=service.ask(new QaAskCommand(request.getSessionId(),request.getClientRequestId(),request.getQuestion(),(request.getJurisdictionCode() == null ? "CN" : request.getJurisdictionCode()),request.getAsOfDate()==null? LocalDate.now():request.getAsOfDate(),token));
  return ResponseEntity.status("GENERATING".equals(result.status().name())?202:200).body(ApiResponse.success(toVo(result)));
 }
 static String failureMessage(QaAskResult result) {
  return QaAskDiagnostic.valueOf(result.diagnosticCode()).publicMessage();
 }

 static QaAskResultVO toVo(QaAskResult result) {
  String summary = result.status() == QaAnswerStatus.FAILED ? failureMessage(result) : result.conclusionSummary();
  return new QaAskResultVO(result.sessionId(), result.sessionToken(), result.answerId(), result.status().name(),
    new QaAskAnswerVO(summary, result.actionSteps(), result.evidenceChecklist(), result.cautions(), result.disclaimer()),
    result.citations().stream().map(c -> new QaAskCitationVO(c.citationNo(), c.chunkRefId(),
      c.documentVersionId(), c.sourceTitle(), c.sourceLabel(), c.section(), c.articleNo(), c.quote(),
      c.sourceUrl(), c.relevanceScore())).toList(), result.degraded(), result.diagnosticCode());
 }
}
