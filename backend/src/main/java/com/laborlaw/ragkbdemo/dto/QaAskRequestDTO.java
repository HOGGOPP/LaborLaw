package com.laborlaw.ragkbdemo.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import java.time.LocalDate;

@Data
public class QaAskRequestDTO {
 @Pattern(regexp = "^[0-9A-HJKMNP-TV-Z]{26}$") private String sessionId;
 @NotBlank @Size(max = 64) private String clientRequestId;
 @NotBlank @Size(min = 2, max = 2000) private String question;
 @Pattern(regexp = "^CN$") private String jurisdictionCode = "CN";
 private LocalDate asOfDate;
 private boolean supportsAgentTrace;
 private Continuation continuation;

 // Jackson normally coerces "true" and 1 to true. Only a JSON boolean can opt in.
 @JsonSetter("supportsAgentTrace")
 private void readTraceCapability(Object value) {
  if (value != null && !(value instanceof Boolean)) {
   throw new IllegalArgumentException("supportsAgentTrace must be a boolean");
  }
  supportsAgentTrace = Boolean.TRUE.equals(value);
 }

 @JsonIgnore
 @AssertTrue(message = "continuation requires supportsAgentTrace and sessionId")
 public boolean isContinuationAllowed() {
  return continuation == null || (supportsAgentTrace && sessionId != null);
 }

 public void setClientRequestId(String clientRequestId) { this.clientRequestId=normalize(clientRequestId); }
 public void setQuestion(String question) { this.question=normalize(question); }
 private String normalize(String value) { return value == null ? null : value.strip(); }
}
