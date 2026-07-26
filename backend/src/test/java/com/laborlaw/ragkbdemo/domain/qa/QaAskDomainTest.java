package com.laborlaw.ragkbdemo.domain.qa;

import com.laborlaw.ragkbdemo.config.QaAskProperties;
import com.laborlaw.ragkbdemo.security.SessionTokenService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QaAskDomainTest {
    private static final String SESSION_ID = "01K00000000000000000000000";
    private static final String ANSWER_ID = "01K0EXAMPLEANSWERPUBLIC000";
    private static final LocalDate DATE = LocalDate.of(2026, 7, 25);

    @Test
    void normalizesCommandFieldsButPreservesThePresentedSessionTokenExactly() {
        SessionTokenService tokenService = new SessionTokenService();
        SessionTokenService.SessionToken issued = tokenService.issue();
        String wrappedToken = " " + issued.rawToken() + " ";

        QaAskCommand newSession = new QaAskCommand(null, "new-request", "question", "CN", DATE, null);
        QaAskCommand command = new QaAskCommand("  " + SESSION_ID + "  ", "  request-1  ", "  question  ", " CN ", DATE, wrappedToken);
        QaAskCommand absentToken = new QaAskCommand(SESSION_ID, "request-2", "question", "CN", DATE, null);

        assertThat(newSession.sessionId()).isNull();
        assertThat(command.sessionId()).isEqualTo(SESSION_ID);
        assertThat(command.clientRequestId()).isEqualTo("request-1");
        assertThat(command.question()).isEqualTo("question");
        assertThat(command.jurisdictionCode()).isEqualTo("CN");
        assertThat(command.sessionToken()).isEqualTo(wrappedToken);
        assertThat(tokenService.matches(command.sessionToken(), issued.sha256())).isFalse();
        assertThat(absentToken.sessionToken()).isNull();
        assertThatThrownBy(() -> new QaAskCommand("not-a-public-id", "id", "question", "CN", DATE, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("sessionId must be a 26-character public ID");
    }

    @Test
    void copiesResultListsAndAcceptsOnlySafeDiagnosticEnums() {
        List<String> actionSteps = new ArrayList<>(List.of(" step "));
        QaAskCitation citation = citation(1, 11L, 22L);
        QaAskResult result = new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.COMPLETED,
                " conclusion ", actionSteps, List.of(" proof "), List.of(" caution "),
                " disclaimer ", List.of(citation), false, " ignored ");
        QaAskResult degraded = new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.FAILED,
                null, List.of(), List.of(), List.of(), null, List.of(), true, " chat_timeout ");
        actionSteps.clear();

        assertThat(result.conclusionSummary()).isEqualTo("conclusion");
        assertThat(result.actionSteps()).containsExactly("step");
        assertThatThrownBy(() -> result.actionSteps().add("another")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(result.diagnosticCode()).isNull();
        assertThat(degraded.diagnosticCode()).isEqualTo("CHAT_TIMEOUT");
        assertThatThrownBy(() -> new QaAskResult(SESSION_ID, null, ANSWER_ID, QaAnswerStatus.FAILED,
                null, List.of(), List.of(), List.of(), null, List.of(), true,
                "provider raw response: credentials and body"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("diagnosticCode must be a known QA diagnostic");
        assertThatThrownBy(() -> citation(0, 11L, 22L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> citation(1, 0L, 22L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> citation(1, 11L, 0L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesEveryBoundedServerControlledQaProperty() {
        QaAskProperties properties = new QaAskProperties();
        assertThat(properties.getTopK()).isEqualTo(5);
        assertThat(properties.getStaleAfter()).isEqualTo(Duration.ofMinutes(10));
        properties.setTopK(1); assertThat(properties.getTopK()).isEqualTo(1);
        properties.setTopK(10); assertThat(properties.getTopK()).isEqualTo(10);
        assertThatThrownBy(() -> properties.setTopK(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setTopK(11)).isInstanceOf(IllegalArgumentException.class);
        properties.setMinScore(0); assertThat(properties.getMinScore()).isZero();
        properties.setMinScore(1); assertThat(properties.getMinScore()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMinScore(-0.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMinScore(1.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMinScore(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        properties.setMaxQuoteChars(1); assertThat(properties.getMaxQuoteChars()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMaxQuoteChars(0)).isInstanceOf(IllegalArgumentException.class);
        properties.setMaxContextChars(1); assertThat(properties.getMaxContextChars()).isEqualTo(1);
        assertThatThrownBy(() -> properties.setMaxContextChars(0)).isInstanceOf(IllegalArgumentException.class);
        properties.setSessionDays(1); assertThat(properties.getSessionDays()).isEqualTo(1);
        properties.setSessionDays(90); assertThat(properties.getSessionDays()).isEqualTo(90);
        assertThatThrownBy(() -> properties.setSessionDays(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setSessionDays(91)).isInstanceOf(IllegalArgumentException.class);
        properties.setSequenceRetries(1); assertThat(properties.getSequenceRetries()).isEqualTo(1);
        properties.setSequenceRetries(5); assertThat(properties.getSequenceRetries()).isEqualTo(5);
        assertThatThrownBy(() -> properties.setSequenceRetries(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setSequenceRetries(6)).isInstanceOf(IllegalArgumentException.class);
        properties.setStaleAfter(Duration.ofMillis(1)); assertThat(properties.getStaleAfter()).isEqualTo(Duration.ofMillis(1));
        assertThatThrownBy(() -> properties.setStaleAfter(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setStaleAfter(Duration.ofMillis(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bindsEveryQaServerLimitToAnEnvironmentVariable() throws IOException {
        String yaml = new String(getClass().getClassLoader().getResourceAsStream("application.yml").readAllBytes(), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        assertThat(yaml).contains("rag:\n  qa:", "top-k: ${RAG_QA_TOP_K:", "min-score: ${RAG_QA_MIN_SCORE:",
                "max-quote-chars: ${RAG_QA_MAX_QUOTE_CHARS:", "max-context-chars: ${RAG_QA_MAX_CONTEXT_CHARS:",
                "session-days: ${RAG_QA_SESSION_DAYS:", "sequence-retries: ${RAG_QA_SEQUENCE_RETRIES:",
                "stale-after: ${RAG_QA_STALE_AFTER:");
    }

    private QaAskCitation citation(int citationNo, long chunkRefId, long documentVersionId) {
        return new QaAskCitation(citationNo, chunkRefId, documentVersionId, " title ", " label ", " section ", " article ", " quote ",
                " https://example.test/law ", new BigDecimal("0.91"));
    }
}
