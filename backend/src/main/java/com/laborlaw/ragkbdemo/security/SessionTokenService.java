package com.laborlaw.ragkbdemo.security;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class SessionTokenService {
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    public SessionToken issue() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new SessionToken(rawToken, hash(rawToken));
    }

    public String hash(String rawToken) {
        if (!isValidToken(rawToken)) throw new IllegalArgumentException("Malformed session token");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.US_ASCII));
            return hex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    public boolean matches(String rawToken, String expectedHash) {
        if (!isValidToken(rawToken) || !isSha256(expectedHash)) return false;
        return MessageDigest.isEqual(expectedHash.getBytes(StandardCharsets.US_ASCII), hash(rawToken).getBytes(StandardCharsets.US_ASCII));
    }

    private boolean isValidToken(String rawToken) {
        if (rawToken == null || !rawToken.matches("[A-Za-z0-9_-]{43}")) return false;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(rawToken);
            return decoded.length == TOKEN_BYTES
                    && Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(rawToken);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private boolean isSha256(String expectedHash) {
        return expectedHash != null && expectedHash.matches("[0-9a-f]{64}");
    }

    private String hex(byte[] values) {
        StringBuilder result = new StringBuilder(values.length * 2);
        for (byte value : values) {
            result.append(Character.forDigit((value >>> 4) & 0xF, 16));
            result.append(Character.forDigit(value & 0xF, 16));
        }
        return result.toString();
    }

    public record SessionToken(String rawToken, String sha256) { }
}