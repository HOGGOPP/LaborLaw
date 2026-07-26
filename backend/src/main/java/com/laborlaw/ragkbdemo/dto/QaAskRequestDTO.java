package com.laborlaw.ragkbdemo.dto;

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
 public void setClientRequestId(String clientRequestId) { this.clientRequestId=normalize(clientRequestId); }
 public void setQuestion(String question) { this.question=normalize(question); }
 private String normalize(String value) { return value == null ? null : value.strip(); }
}
