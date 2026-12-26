package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.service.QaAskService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(QaAskController.class)
class QaAskControllerTest {
 private static final String SID="0123456789ABCDEFGHJKMNPQRS", AID="0123456789ABCDEFGHJKMNPQRS";
 @Autowired MockMvc mvc;
 @MockBean QaAskService service;
 @MockBean AdminAccessInterceptor adminAccessInterceptor;
 @MockBean AdminAuditInterceptor adminAuditInterceptor;
 @Test void newSessionReturnsTokenAndCamelCasePublicResult() throws Exception {
  when(service.ask(any())).thenReturn(result(QaAnswerStatus.COMPLETED,"new-token"));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN")))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.sessionId").value(SID)).andExpect(jsonPath("$.data.sessionToken").value("new-token"))
   .andExpect(jsonPath("$.data.answer.conclusionSummary").value("answer")).andExpect(jsonPath("$.data.answerId").value(AID))
   .andExpect(jsonPath("$.data.answerInternalId").doesNotExist()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("provider-body"))));
 }
 @Test void generatingUses202AndExistingTokenIsPassedUnchanged() throws Exception {
  when(service.ask(any())).thenReturn(result(QaAnswerStatus.GENERATING,null));
  mvc.perform(post("/api/qa/ask").header("X-QA-Session-Token","existing-token").contentType(MediaType.APPLICATION_JSON).content(body(SID,"CN"))).andExpect(status().isAccepted()).andExpect(jsonPath("$.data.sessionToken").doesNotExist());
  ArgumentCaptor<com.laborlaw.ragkbdemo.domain.qa.QaAskCommand> c=ArgumentCaptor.forClass(com.laborlaw.ragkbdemo.domain.qa.QaAskCommand.class); verify(service).ask(c.capture()); assertThat(c.getValue().sessionToken()).isEqualTo("existing-token");
 }
 @Test void validatesPublicContract() throws Exception {
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body("bad","US"))).andExpect(status().isBadRequest());
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content("{\"clientRequestId\":\"\",\"question\":\"x\"}")).andExpect(status().isBadRequest());
 }
 @Test void validatesLengthsAfterNormalizingClientText() throws Exception {
  when(service.ask(any())).thenReturn(result(QaAnswerStatus.COMPLETED,null));
  String clientRequestId="r".repeat(64);
  String question="q".repeat(2000);
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON)
    .content("{\"clientRequestId\":\"  "+clientRequestId+"  \",\"question\":\"  "+question+"  \"}"))
   .andExpect(status().isOk());
  ArgumentCaptor<com.laborlaw.ragkbdemo.domain.qa.QaAskCommand> captor=ArgumentCaptor.forClass(com.laborlaw.ragkbdemo.domain.qa.QaAskCommand.class);
  verify(service).ask(captor.capture());
  assertThat(captor.getValue().clientRequestId()).isEqualTo(clientRequestId);
  assertThat(captor.getValue().question()).isEqualTo(question);
  reset(service);
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON)
    .content("{\"clientRequestId\":\" request \",\"question\":\"  q  \"}"))
   .andExpect(status().isBadRequest());
  verifyNoInteractions(service);
 }
 @Test void mapsServiceAuthAndSafeQaFailures() throws Exception {
  when(service.ask(any())).thenThrow(new ApiOperationException(401,"Unauthorized"));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN"))).andExpect(status().isUnauthorized());
  reset(service);
  when(service.ask(any())).thenThrow(new QaAskException(502,"ANSWER_STRUCTURE_INVALID","The answer could not be completed safely.",result(QaAnswerStatus.FAILED,null)));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN"))).andExpect(status().isBadGateway()).andExpect(jsonPath("$.data.diagnosticCode").value("ANSWER_STRUCTURE_INVALID"));
 }

 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.CsvSource({"CHAT_UNAVAILABLE,大模型服务暂不可用","CHAT_TIMEOUT,大模型响应超时","CHAT_RATE_LIMITED,大模型请求已限流"})
 void presentsFixedChineseChatFailures(String diagnostic, String expected) throws Exception {
  QaAskResult failure = new QaAskResult(SID,null,AID,QaAnswerStatus.FAILED,"private provider",List.of(),List.of(),List.of(),
    StructuredLegalAnswer.FIXED_DISCLAIMER,List.of(),true,diagnostic);
  when(service.ask(any())).thenThrow(new QaAskException(503,diagnostic,QaAskException.MESSAGE,failure));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN")))
   .andExpect(status().isServiceUnavailable())
   .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString(expected)))
   .andExpect(jsonPath("$.data.answer.conclusionSummary").value(org.hamcrest.Matchers.containsString(expected)))
   .andExpect(jsonPath("$.data.diagnosticCode").value(diagnostic))
   .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private provider"))));
 }

 @Test void mapsForbiddenAnd503WithOnlyPublicResult() throws Exception {
  when(service.ask(any())).thenThrow(new ApiOperationException(403,"Forbidden"));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN"))).andExpect(status().isForbidden()).andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
  reset(service); when(service.ask(any())).thenThrow(new QaAskException(503,"CHAT_UNAVAILABLE","The answer could not be completed safely.",new QaAskResult(SID,"issued-once",AID,QaAnswerStatus.FAILED,"answer",List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER,List.of(),true,"CHAT_UNAVAILABLE")));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN"))).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.data.sessionToken").value("issued-once")).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("provider-body"))));
 }
 private QaAskResult result(QaAnswerStatus status,String token) { return new QaAskResult(SID,token,AID,status,"answer",List.of(),List.of(),List.of(),StructuredLegalAnswer.FIXED_DISCLAIMER,List.of(),status==QaAnswerStatus.FAILED,"ANSWER_STRUCTURE_INVALID"); }
 private String body(String session,String jurisdiction) { return "{\"sessionId\":"+(session==null?"null":"\""+session+"\"")+",\"clientRequestId\":\"request-1\",\"question\":\"valid question\",\"jurisdictionCode\":\""+jurisdiction+"\"}"; }
}
