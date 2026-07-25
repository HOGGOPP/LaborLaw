package com.laborlaw.ragkbdemo.support;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

@Component
public class PublicIdGenerator {

    private static final String ALPHABET =
            "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int LENGTH = 26;
    private final SecureRandom random = new SecureRandom();

    public String nextId() {
        StringBuilder value = new StringBuilder(LENGTH);
        for (int index = 0; index < LENGTH; index++) {
            value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return value.toString();
    }
}
