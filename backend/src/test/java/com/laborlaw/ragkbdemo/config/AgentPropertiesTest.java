package com.laborlaw.ragkbdemo.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentPropertiesTest {
    @EnableConfigurationProperties(AgentProperties.class)
    static class Binding { }

    @Test
    void defaultsKeepBothCandidatesOffAndLeaveTimeForPersistence() {
        AgentProperties properties = new AgentProperties();
        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.isToolsEnabled()).isTrue();
        assertThat(properties.getTotalBudget()).isEqualTo(Duration.ofSeconds(220));
        assertThat(properties.getMaxRetrievalSteps()).isEqualTo(3);
        assertThat(properties.getMaxConcurrency()).isEqualTo(2);
        assertThat(properties.isBm25LongQueryEnabled()).isFalse();
        assertThat(properties.getBm25LongQueryThreshold()).isEqualTo(80);
        assertThat(properties.getBm25LongQueryMinMatchPercent()).isEqualTo(30);
    }

    @Test
    void bindsAgentSettingsUnderOnePrefix() {
        new ApplicationContextRunner().withUserConfiguration(Binding.class)
                .withPropertyValues("rag.agent.enabled=true", "rag.agent.tools-enabled=false",
                        "rag.agent.total-budget=95s",
                        "rag.agent.max-retrieval-steps=2", "rag.agent.max-concurrency=1",
                        "rag.agent.bm25-long-query-enabled=true", "rag.agent.bm25-long-query-threshold=120",
                        "rag.agent.bm25-long-query-min-match-percent=40")
                .run(context -> {
                    AgentProperties properties = context.getBean(AgentProperties.class);
                    assertThat(properties.isEnabled()).isTrue();
                    assertThat(properties.isToolsEnabled()).isFalse();
                    assertThat(properties.getTotalBudget()).isEqualTo(Duration.ofSeconds(95));
                    assertThat(properties.getMaxRetrievalSteps()).isEqualTo(2);
                    assertThat(properties.getMaxConcurrency()).isEqualTo(1);
                    assertThat(properties.isBm25LongQueryEnabled()).isTrue();
                    assertThat(properties.getBm25LongQueryThreshold()).isEqualTo(120);
                    assertThat(properties.getBm25LongQueryMinMatchPercent()).isEqualTo(40);
                });
    }

    @Test
    void rejectsInvalidLimitsBeforeUse() {
        AgentProperties properties = new AgentProperties();
        assertThatThrownBy(() -> properties.setTotalBudget(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setTotalBudget(Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setTotalBudget(Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setTotalBudget(Duration.ofSeconds(240))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxRetrievalSteps(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxRetrievalSteps(4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxConcurrency(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setMaxConcurrency(3)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setBm25LongQueryThreshold(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setBm25LongQueryThreshold(2001)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setBm25LongQueryMinMatchPercent(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.setBm25LongQueryMinMatchPercent(101)).isInstanceOf(IllegalArgumentException.class);
    }
}
