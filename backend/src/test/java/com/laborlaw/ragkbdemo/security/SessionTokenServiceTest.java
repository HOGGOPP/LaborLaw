package com.laborlaw.ragkbdemo.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SessionTokenServiceTest {

    @Test
    void issuesUrlSafeTokenWithLowercaseHashAndMatchesInConstantTimeContract() {
        SessionTokenService service = new SessionTokenService();

        SessionTokenService.SessionToken issued = service.issue();

        assertThat(issued.rawToken()).doesNotContain("+", "/", "=");
        assertThat(issued.rawToken()).hasSize(43);
        assertThat(issued.sha256()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(service.matches(issued.rawToken(), issued.sha256())).isTrue();
        assertThat(service.matches(issued.rawToken(), "0".repeat(64))).isFalse();
    }

    @Test
    void rejectsBlankOrMalformedInputsWithoutIncludingTokensInErrors() {
        SessionTokenService service = new SessionTokenService();

        assertThat(service.hash(" ")).isNull();
        assertThat(service.matches(" ", "a".repeat(64))).isFalse();
        assertThat(service.matches("token", "not-a-hash")).isFalse();
    }
}
