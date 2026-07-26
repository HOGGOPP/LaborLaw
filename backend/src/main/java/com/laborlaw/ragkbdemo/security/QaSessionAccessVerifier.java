package com.laborlaw.ragkbdemo.security;

import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.exception.ApiOperationException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
public class QaSessionAccessVerifier {
    private final SessionTokenService tokenService;

    public QaSessionAccessVerifier(SessionTokenService tokenService) {
        this.tokenService = tokenService;
    }

    public void verify(QaSession session, String rawToken, LocalDateTime now) {
        if (rawToken == null) {
            throw new ApiOperationException(401, "Session token is required");
        }
        if (session == null || !tokenService.matches(rawToken, session.getAccessTokenHash())) {
            throw new ApiOperationException(403, "Session access denied");
        }
        if (!"ACTIVE".equals(session.getStatus())
                || session.getExpiresAt() == null
                || !session.getExpiresAt().isAfter(now)) {
            throw new ApiOperationException(403, "Session is unavailable");
        }
    }
}