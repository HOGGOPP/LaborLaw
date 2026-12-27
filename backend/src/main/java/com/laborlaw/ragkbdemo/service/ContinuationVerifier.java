package com.laborlaw.ragkbdemo.service;

import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Authorizes a same-session continuation request against the persisted parent answer
 * and its server-defined {@code missing_params} whitelist.
 */
@Component
public class ContinuationVerifier {
    private static final String SESSION_UNAVAILABLE = "Session is unavailable";
    private static final String PARENT_UNAVAILABLE = "Continuation parent answer is unavailable";
    private static final String CONTINUATION_NOT_ALLOWED = "Continuation is not allowed";
    private static final String PARAMETER_INVALID = "Continuation parameter is invalid";

    private static final Pattern DECIMAL_MONEY = Pattern.compile("\\d+(?:\\.\\d{1,2})?");
    private static final Pattern NON_NEGATIVE_INT = Pattern.compile("\\d+");
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final DateTimeFormatter STRICT_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final Set<String> APPLICANT_OPTIONS = Set.of("EMPLOYER", "INDIVIDUAL");

    private final QaAnswerMapper answerMapper;
    private final AgentTraceCodec traceCodec;

    public ContinuationVerifier(QaAnswerMapper answerMapper, AgentTraceCodec traceCodec) {
        if (answerMapper == null || traceCodec == null) {
            throw new IllegalArgumentException("continuation verifier dependencies must not be null");
        }
        this.answerMapper = answerMapper;
        this.traceCodec = traceCodec;
    }

    public VerifiedContinuation verify(QaSession session, Continuation continuation) {
        return verify(session, continuation, LocalDateTime.now());
    }

    public VerifiedContinuation verify(QaSession session, Continuation continuation, LocalDateTime now) {
        if (session == null || session.getId() == null || session.getId() <= 0) {
            throw new ApiOperationException(403, PARENT_UNAVAILABLE);
        }
        if (now == null) {
            throw new IllegalArgumentException("now must not be null");
        }
        if (!"ACTIVE".equals(session.getStatus())
                || session.getExpiresAt() == null
                || !session.getExpiresAt().isAfter(now)) {
            throw new ApiOperationException(403, SESSION_UNAVAILABLE);
        }
        if (continuation == null) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }

        QaAnswer parent = answerMapper.selectByPublicIdAndSessionId(
                continuation.parentAnswerId(), session.getId());
        if (parent == null || parent.getId() == null || parent.getId() <= 0) {
            throw new ApiOperationException(403, PARENT_UNAVAILABLE);
        }

        QaAnswerStatus parentStatus = parseStatus(parent.getAnswerStatus());
        if (parentStatus != QaAnswerStatus.COMPLETED && parentStatus != QaAnswerStatus.INSUFFICIENT) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }

        AgentTrace trace = traceCodec.decode(parent.getAgentTrace());
        if (trace == null || trace.missingParams().isEmpty()) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }
        if (parentStatus == QaAnswerStatus.COMPLETED && !trace.partial()) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }
        if (parentStatus == QaAnswerStatus.INSUFFICIENT && trace.partial()) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }

        boolean itemAwaitingParams = trace.items().stream().anyMatch(item ->
                item.itemId().equals(continuation.itemId())
                        && item.status() == AgentTrace.ItemStatus.MISSING_PARAMS);
        if (!itemAwaitingParams) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }

        List<MissingParam> descriptors = trace.missingParams().stream()
                .filter(param -> param.itemId().equals(continuation.itemId()))
                .toList();
        if (descriptors.isEmpty()) {
            throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
        }

        ToolRegistry.Tool resolvedTool = resolveSingleTool(descriptors);
        Set<MissingParam.Key> allowedKeys = EnumSet.noneOf(MissingParam.Key.class);
        for (MissingParam descriptor : descriptors) {
            allowedKeys.add(descriptor.key());
        }

        Map<MissingParam.Key, String> params = continuation.params();
        for (Map.Entry<MissingParam.Key, String> entry : params.entrySet()) {
            MissingParam.Key key = entry.getKey();
            if (!allowedKeys.contains(key)) {
                throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
            }
            validateParamValue(key, entry.getValue());
        }
        validateDateRange(params);

        return new VerifiedContinuation(
                parent.getId(),
                parent.getPublicId(),
                continuation.itemId(),
                resolvedTool,
                params);
    }

    private QaAnswerStatus parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return QaAnswerStatus.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private ToolRegistry.Tool resolveSingleTool(List<MissingParam> descriptors) {
        ToolRegistry.Tool tool = null;
        for (MissingParam descriptor : descriptors) {
            if (descriptor.tool() == null) {
                throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
            }
            if (tool == null) {
                tool = descriptor.tool();
            } else if (tool != descriptor.tool()) {
                throw new ApiOperationException(400, CONTINUATION_NOT_ALLOWED);
            }
        }
        return tool;
    }

    private void validateParamValue(MissingParam.Key key, String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
        String value = rawValue.strip();
        switch (key) {
            case MONTHLY_WAGE -> validateMoney(value);
            case UNPAID_MONTHS -> validateBoundedInt(value, 1, 11);
            case SERVICE_MONTHS -> validateBoundedInt(value, 0, Integer.MAX_VALUE);
            case START_DATE, END_DATE, EVENT_DATE -> parseStrictDate(value);
            case APPLICANT -> {
                if (!APPLICANT_OPTIONS.contains(value)) {
                    throw new ApiOperationException(400, PARAMETER_INVALID);
                }
            }
        }
    }

    private void validateMoney(String value) {
        if (!DECIMAL_MONEY.matcher(value).matches()) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
        try {
            BigDecimal amount = new BigDecimal(value);
            if (amount.compareTo(BigDecimal.ZERO) < 0 || amount.scale() > 2) {
                throw new ApiOperationException(400, PARAMETER_INVALID);
            }
        } catch (NumberFormatException ignored) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
    }

    private void validateBoundedInt(String value, int min, int max) {
        if (!NON_NEGATIVE_INT.matcher(value).matches()) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < min || parsed > max) {
                throw new ApiOperationException(400, PARAMETER_INVALID);
            }
        } catch (NumberFormatException ignored) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
    }

    private LocalDate parseStrictDate(String value) {
        if (!ISO_DATE.matcher(value).matches()) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
        try {
            return LocalDate.parse(value, STRICT_DATE_FORMATTER);
        } catch (DateTimeParseException ignored) {
            throw new ApiOperationException(400, PARAMETER_INVALID);
        }
    }

    private void validateDateRange(Map<MissingParam.Key, String> params) {
        String start = params.get(MissingParam.Key.START_DATE);
        String end = params.get(MissingParam.Key.END_DATE);
        if (start != null && end != null) {
            LocalDate startDate = parseStrictDate(start.strip());
            LocalDate endDate = parseStrictDate(end.strip());
            if (endDate.isBefore(startDate)) {
                throw new ApiOperationException(400, PARAMETER_INVALID);
            }
        }
    }

    public record VerifiedContinuation(
            long parentAnswerInternalId,
            String parentAnswerId,
            String itemId,
            ToolRegistry.Tool tool,
            Map<MissingParam.Key, String> params) {
        public VerifiedContinuation {
            params = Map.copyOf(params);
        }

        @Override
        public String toString() {
            return "VerifiedContinuation[parentAnswerId=" + parentAnswerId
                    + ", itemId=" + itemId + ", tool=" + tool + "]";
        }
    }
}
