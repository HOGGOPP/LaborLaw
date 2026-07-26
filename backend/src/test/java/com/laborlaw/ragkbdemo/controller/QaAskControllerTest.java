package com.laborlaw.ragkbdemo.controller;

import com.laborlaw.ragkbdemo.domain.qa.*;
import com.laborlaw.ragkbdemo.service.QaAskService;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class QaAskControllerTest {
 @Test void responseAdapterUsesCamelCaseAndNoInternalId() {
  QaAskResult result=new QaAskResult("01K0EXAMPLESESSIONPUBLIC00", "new-token", "01K0EXAMPLEANSWERPUBLIC000", QaAnswerStatus.COMPLETED, "answer", List.of(), List.of(), List.of(), "disclaimer", List.of(), false, null);
  var vo=QaAskController.toVo(result);
  assertThat(vo.sessionId()).isEqualTo("01K0EXAMPLESESSIONPUBLIC00");
  assertThat(vo.answerId()).isEqualTo("01K0EXAMPLEANSWERPUBLIC000");
  assertThat(vo.answer().conclusionSummary()).isEqualTo("answer");
 }
}
