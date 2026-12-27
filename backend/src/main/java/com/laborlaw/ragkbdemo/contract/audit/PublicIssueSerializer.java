package com.laborlaw.ragkbdemo.contract.audit;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue;
import org.springframework.boot.jackson.JsonComponent;

import java.io.IOException;

import static com.laborlaw.ragkbdemo.contract.api.ContractReviewIssue.VerificationStatus.VERIFIED;

/** The frozen record requires a Level internally. Never expose a placeholder as a risk classification. */
@JsonComponent
public final class PublicIssueSerializer extends JsonSerializer<ContractReviewIssue> {
    @Override
    public void serialize(ContractReviewIssue issue, JsonGenerator json, SerializerProvider provider) throws IOException {
        json.writeStartObject();
        json.writeStringField("issueId", issue.issueId());
        json.writeStringField("clauseId", issue.clauseId());
        json.writeStringField("ruleId", issue.ruleId());
        json.writeObjectField("level", issue.verificationStatus() == VERIFIED ? issue.level() : null);
        json.writeObjectField("verificationStatus", issue.verificationStatus());
        json.writeStringField("reason", issue.reason());
        json.writeObjectField("citationNos", issue.citationNos());
        json.writeStringField("suggestion", issue.suggestion());
        json.writeObjectField("unverifiedReasonCode", issue.unverifiedReasonCode());
        json.writeEndObject();
    }
}
