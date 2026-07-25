package com.laborlaw.ragkbdemo.support;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PublicIdGeneratorTest {

    @Test
    void createsTwentySixCharacterCrockfordIds() {
        PublicIdGenerator generator = new PublicIdGenerator();

        Set<String> values = IntStream.range(0, 100)
                .mapToObj(ignored -> generator.nextId())
                .collect(Collectors.toSet());

        assertThat(values).hasSize(100);
        assertThat(values).allMatch(value ->
                value.matches("[0-9ABCDEFGHJKMNPQRSTVWXYZ]{26}"));
    }
}
