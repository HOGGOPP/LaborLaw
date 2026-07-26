package com.laborlaw.ragkbdemo.service;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import static org.assertj.core.api.Assertions.assertThat;

class QaAskServiceTest {
 @Test void orchestrationEntryPointIsNotTransactional() throws Exception {
  assertThat(QaAskService.class.getMethod("ask", com.laborlaw.ragkbdemo.domain.qa.QaAskCommand.class).getAnnotation(Transactional.class)).isNull();
 }
}
