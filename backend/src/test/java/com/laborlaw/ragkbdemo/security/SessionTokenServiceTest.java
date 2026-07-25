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
    void rejectsBlankAndMalformedTokensWithoutIncludingThemInErrors() {
        SessionTokenService service = new SessionTokenService();

        assertThat(service.hash(" ")).isNull();
        assertThat(service.hash("short")).isNull();
        assertThat(service.hash("a".repeat(42))).isNull();
        assertThat(service.hash("a".repeat(42) + "+")).isNull();
        assertThat(service.hash("a".repeat(42) + "=")).isNull();
        assertThat(service.hash("\u4ee4\u724c")).isNull();
        assertThat(service.hash("A".repeat(42) + "B")).isNull();
        SessionTokenService.SessionToken issued = service.issue();
        assertThat(service.matches(issued.rawToken(), "A".repeat(64))).isFalse();
        assertThat(service.matches(issued.rawToken(), "a".repeat(63))).isFalse();
        assertThat(service.matches(" ", "a".repeat(64))).isFalse();
        assertThat(service.matches("token", "not-a-hash")).isFalse();
        assertThat(service.matches("short", "a".repeat(64))).isFalse();
        assertThat(service.matches("a".repeat(42) + "+", "a".repeat(64))).isFalse();
        assertThat(service.matches("\u4ee4\u724c", "a".repeat(64))).isFalse();
        assertThat(service.matches("A".repeat(42) + "B", "a".repeat(64))).isFalse();
    }
}
