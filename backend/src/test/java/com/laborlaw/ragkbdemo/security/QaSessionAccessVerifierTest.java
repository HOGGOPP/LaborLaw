package com.laborlaw.ragkbdemo.security;

import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QaSessionAccessVerifierTest {
    private static final String RAW_TOKEN = "A".repeat(43);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 7, 26, 12, 0);

    private final SessionTokenService tokenService = new SessionTokenService();
    private final QaSessionAccessVerifier verifier = new QaSessionAccessVerifier(tokenService);

    @Test
    void acceptsActiveSessionWithMatchingToken() {
        QaSession session = activeSession();
        session.setAccessTokenHash(tokenService.hash(RAW_TOKEN));

        verifier.verify(session, RAW_TOKEN, NOW);
    }

    @Test
    void rejectsMissingToken() {
        assertThatThrownBy(() -> verifier.verify(activeSession(), null, NOW))
                .isInstanceOf(ApiOperationException.class)
                .satisfies(ex -> assertThat(((ApiOperationException) ex).getStatusCode()).isEqualTo(401))
                .hasMessage("Session token is required");
    }

    @Test
    void rejectsHashMismatchAndLegacyNullHash() {
        QaSession mismatch = activeSession();
        mismatch.setAccessTokenHash(tokenService.issue().sha256());
        assertUnavailableAccess(mismatch);

        QaSession legacy = activeSession();
        legacy.setAccessTokenHash(null);
        assertUnavailableAccess(legacy);
    }

    @Test
    void rejectsInactiveSessionAndMissingExpiry() {
        QaSession inactive = activeSession();
        inactive.setStatus("CLOSED");
        assertUnavailable(inactive);

        QaSession missingExpiry = activeSession();
        missingExpiry.setExpiresAt(null);
        assertUnavailable(missingExpiry);
    }

    @Test
    void rejectsExpiredSessionWithoutRevealingTokenDetails() {
        QaSession session = activeSession();
        session.setExpiresAt(NOW.minusSeconds(1));

        assertUnavailable(session);
    }

    private void assertUnavailableAccess(QaSession session) {
        assertThatThrownBy(() -> verifier.verify(session, RAW_TOKEN, NOW))
                .isInstanceOf(ApiOperationException.class)
                .satisfies(ex -> assertThat(((ApiOperationException) ex).getStatusCode()).isEqualTo(403))
                .hasMessage("Session access denied");
    }

    private void assertUnavailable(QaSession session) {
        assertThatThrownBy(() -> verifier.verify(session, RAW_TOKEN, NOW))
                .isInstanceOf(ApiOperationException.class)
                .satisfies(ex -> assertThat(((ApiOperationException) ex).getStatusCode()).isEqualTo(403))
                .hasMessage("Session is unavailable");
    }

    private QaSession activeSession() {
        QaSession session = new QaSession();
        session.setStatus("ACTIVE");
        session.setExpiresAt(NOW.plusHours(1));
        session.setAccessTokenHash(tokenService.hash(RAW_TOKEN));
        return session;
    }
}
