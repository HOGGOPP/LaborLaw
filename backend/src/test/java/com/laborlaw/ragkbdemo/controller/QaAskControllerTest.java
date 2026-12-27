package com.laborlaw.ragkbdemo.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.config.AdminAccessInterceptor;
import com.laborlaw.ragkbdemo.config.AdminAuditInterceptor;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCitation;
import com.laborlaw.ragkbdemo.domain.qa.QaAskCommand;
import com.laborlaw.ragkbdemo.domain.qa.QaAskResult;
import com.laborlaw.ragkbdemo.domain.qa.StructuredLegalAnswer;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.exception.QaAskException;
import com.laborlaw.ragkbdemo.service.QaAskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(QaAskController.class)
class QaAskControllerTest {
 private static final String SID="0123456789ABCDEFGHJKMNPQRS", AID="01K10000000000000000000000";
 @Autowired MockMvc mvc;
 @Autowired ObjectMapper mapper;
 @MockBean QaAskService service;
 @MockBean AdminAccessInterceptor adminAccessInterceptor;
 @MockBean AdminAuditInterceptor adminAuditInterceptor;
 @Test void newSessionReturnsTokenAndCamelCasePublicResult() throws Exception {
  when(service.ask(any())).thenReturn(result(QaAnswerStatus.COMPLETED,"new-token"));
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(body(null,"CN")))
   .andExpect(status().isOk()).andExpect(jsonPath("$.data.sessionId").value(SID)).andExpect(jsonPath("$.data.sessionToken").value("new-token"))
   .andExpect(jsonPath("$.data.answer.conclusionSummary").value("answer")).andExpect(jsonPath("$.data.answerId").value(AID))
   .andExpect(jsonPath("$.data.answerInternalId").doesNotExist()).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("provider-body"))));
  verify(service).ask(argThat(command -> !command.supportsAgentTrace() && command.continuation() == null));
 }

 @Test void keepsLegacyJsonUnchangedEvenWhenTraceSupportIsAdvertised() throws Exception {
  when(service.ask(any())).thenReturn(result(QaAnswerStatus.COMPLETED, null));
  String expected = """
    {"sessionId":"%s","sessionToken":null,"answerId":"%s","status":"COMPLETED","answer":{"conclusionSummary":"answer","actionSteps":[],"evidenceChecklist":[],"cautions":[],"disclaimer":"%s"},"citations":[],"degraded":false,"diagnosticCode":null}
    """.formatted(SID, AID, StructuredLegalAnswer.FIXED_DISCLAIMER).strip();
  for (String fields : List.of("", ",\"supportsAgentTrace\":false", ",\"supportsAgentTrace\":true")) {
   String json = mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON)
     .content("{\"clientRequestId\":\"r\",\"question\":\"valid\"" + fields + "}"))
     .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
   assertThat(json).contains("\"data\":" + expected).doesNotContain("agent_trace", "agentTrace", "partial");
  }
 }

 @Test void passesContinuationAndMapsOnlyThePublicProjection() throws Exception {
  when(service.ask(any())).thenReturn(partialResult());
  String json = mvc.perform(post("/api/qa/ask").header("X-QA-Session-Token", "existing-token")
    .contentType(MediaType.APPLICATION_JSON).content("""
      {"sessionId":"%s","clientRequestId":"next","question":"补充参数","supportsAgentTrace":true,
       "continuation":{"parentAnswerId":"%s","itemId":"i2","params":{"monthly_wage":"12345.67"}}}
      """.formatted(SID, AID)))
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.data.status").value("COMPLETED"))
    .andExpect(jsonPath("$.data.agent_trace.version").value(1))
    .andExpect(jsonPath("$.data.agent_trace.route").value("AGENT"))
    .andExpect(jsonPath("$.data.agent_trace.partial").value(true))
    .andExpect(jsonPath("$.data.agent_trace.steps[0].item_id").value("i1"))
    .andExpect(jsonPath("$.data.agent_trace.steps[0].hit_count").value(3))
    .andExpect(jsonPath("$.data.agent_trace.steps[0].elapsed_ms").value(15))
    .andExpect(jsonPath("$.data.agent_trace.steps[0].tool").doesNotHaveJsonPath())
    .andExpect(jsonPath("$.data.agent_trace.items[0].citation_nos[0]").value(1))
    .andExpect(jsonPath("$.data.agent_trace.missing_params[0].item_id").value("i2"))
    .andExpect(jsonPath("$.data.agent_trace.missing_params[0].tool").value("calc_double_wage"))
    .andExpect(jsonPath("$.data.agent_trace.missing_params[0].key").value("unpaid_months"))
    .andExpect(jsonPath("$.data.agent_trace.missing_params[0].constraints.max").value(11))
    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
  ArgumentCaptor<QaAskCommand> captor = ArgumentCaptor.forClass(QaAskCommand.class);
  verify(service).ask(captor.capture());
  QaAskCommand command = captor.getValue();
  assertThat(command.supportsAgentTrace()).isTrue();
  assertThat(command.sessionToken()).isEqualTo("existing-token");
  assertThat(command.continuation().parentAnswerId()).isEqualTo(AID);
  assertThat(command.continuation().itemId()).isEqualTo("i2");
  assertThat(command.continuation().params()).containsEntry(MissingParam.Key.MONTHLY_WAGE, "12345.67");
  assertThat(command.toString()).doesNotContain("12345.67");
  assertThat(json).doesNotContain("12345.67", "continuation", "agentTrace", "missingParams", "itemId", "citationNos");
  assertThat(mapper.treeToValue(mapper.readTree(json).at("/data/agent_trace"), AgentTrace.class))
    .isEqualTo(partialResult().agentTrace());
 }

 @ParameterizedTest
 @ValueSource(strings = {"", ",\"supportsAgentTrace\":false", ",\"supportsAgentTrace\":null"})
 void neverReplaysPartialContentToAnOlderClient(String fields) throws Exception {
  when(service.ask(any())).thenReturn(partialResult());
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON)
    .content("{\"clientRequestId\":\"r\",\"question\":\"valid\"" + fields + "}"))
    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("INSUFFICIENT"))
    .andExpect(jsonPath("$.data.agent_trace").doesNotHaveJsonPath())
    .andExpect(jsonPath("$.data.citations").isEmpty())
    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("partial-content"))));
  verify(service).ask(argThat(command -> !command.supportsAgentTrace()));
 }

 @ParameterizedTest
 @ValueSource(strings = {"1", "\"true\"", "{}", "[]"})
 void rejectsCoercedOptIn(String value) throws Exception {
  mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON)
    .content("{\"clientRequestId\":\"r\",\"question\":\"valid\",\"supportsAgentTrace\":" + value + "}"))
    .andExpect(status().isBadRequest());
  verifyNoInteractions(service);
 }

 @Test void rejectsUnscopedOrInvalidContinuationsWithoutEchoingValues() throws Exception {
  String request = """
    {"sessionId":"%s","clientRequestId":"r","question":"valid","supportsAgentTrace":true,
     "continuation":{"parentAnswerId":"%s","itemId":"i2","params":{"monthly_wage":"12345.67"}}}
    """.formatted(SID, AID);
  for (String bad : List.of(request.replace("true", "false"), request.replace("\"sessionId\":\"" + SID + "\",", ""),
    request.replace(AID, "bad"), request.replace("i2", "invalid"), request.replace("monthly_wage", "bank_account"),
    request.replace("{\"monthly_wage\":\"12345.67\"}", "{}"))) {
   mvc.perform(post("/api/qa/ask").contentType(MediaType.APPLICATION_JSON).content(bad))
     .andExpect(status().isBadRequest())
     .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("12345.67"))));
  }
  verifyNoInteractions(service);
 }

 private QaAskResult partialResult() {
  AgentTrace trace = new AgentTrace(AgentTrace.Route.AGENT, true,
    List.of(new AgentTrace.Step(AgentTrace.StepType.RETRIEVE, "i1", null, 3, 15)),
    List.of(new AgentTrace.Item("i1", AgentTrace.ItemStatus.ANSWERED, List.of(1)),
      new AgentTrace.Item("i2", AgentTrace.ItemStatus.MISSING_PARAMS, List.of())),
    List.of(new MissingParam("i2", ToolRegistry.Tool.CALC_DOUBLE_WAGE, MissingParam.Key.UNPAID_MONTHS, true)));
  QaAskCitation citation = new QaAskCitation(1, 11, 22, "source", "label", "section", "article", "quote",
    "https://example.test", BigDecimal.ONE);
  return new QaAskResult(SID, null, AID, QaAnswerStatus.COMPLETED, "partial-content", List.of(),
    List.of(), List.of(), StructuredLegalAnswer.FIXED_DISCLAIMER, List.of(citation), false, null, trace);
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
