package com.laborlaw.ragkbdemo.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class SafeConfigurationDefaultsTest {

    private static final Path MAIN_CONFIG =
            Path.of("src/main/resources/application.yml");
    private static final Path LOCAL_EXAMPLE =
            Path.of("src/main/resources/application-local.example.yml");

    @Test
    void sensitivePropertiesUseEmptyEnvironmentFallbacks() {
        for (Path path : List.of(MAIN_CONFIG, LOCAL_EXAMPLE)) {
            Properties config = loadYaml(path);
            assertEmptyFallback(config, "spring.datasource.password", "DB_PASSWORD");
            assertEmptyFallback(config, "spring.ai.openai.api-key", "OPENAI_API_KEY");
            assertEmptyFallback(config, "app.admin.accounts", "ADMIN_ACCOUNTS");
            assertEmptyFallback(config, "app.admin.token", "ADMIN_API_TOKEN");
        }

        Properties main = loadYaml(MAIN_CONFIG);
        assertEmptyFallback(main, "rag.ai.elasticsearch.password", "RAG_AI_ELASTICSEARCH_PASSWORD");
        assertEmptyFallback(main, "rag.ai.embedding.api-key", "RAG_AI_EMBEDDING_API_KEY");
        assertEmptyFallback(main, "rag.ai.chat.api-key", "RAG_AI_CHAT_API_KEY");
    }

    @Test
    void trackedConfigurationDoesNotContainUnsafeCredentialDefaults() {
        for (Path path : List.of(MAIN_CONFIG, LOCAL_EXAMPLE)) {
            Properties config = loadYaml(path);
            for (String key : config.stringPropertyNames()) {
                if (key.matches("(?i).*(password|passwd|api[-_]?key|token|secret|accounts)")) {
                    String value = config.getProperty(key);
                    // Never print the rejected value in a test failure.
                    assertThat(value.isEmpty() || value.matches("\\$\\{[A-Z][A-Z0-9_]*:?}"))
                            .as("%s: unsafe credential default for %s", path, key).isTrue();
                }
            }
        }
    }

    private static Properties loadYaml(Path path) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(path));
        return yaml.getObject();
    }

    private static void assertEmptyFallback(Properties config, String key, String variable) {
        assertThat(("${" + variable + ":}").equals(config.getProperty(key)))
                .as("%s must use %s with an empty fallback", key, variable).isTrue();
    }

    @Test
    void ragAiDefaultsStayProviderNeutral() throws IOException {
        String main = Files.readString(MAIN_CONFIG, StandardCharsets.UTF_8);

        assertThat(main)
                .contains("address: ${SERVER_ADDRESS:127.0.0.1}")
                .contains("url: ${DB_URL:jdbc:mysql://127.0.0.1:3306/legal_contract_assistant")
                .contains("url: ${RAG_AI_ELASTICSEARCH_URL:http://127.0.0.1:9200}")
                .contains("base-url: ${RAG_AI_EMBEDDING_BASE_URL:http://127.0.0.1:11434/v1}")
                .contains("dimension: ${RAG_AI_EMBEDDING_DIMENSION:2560}")
                .contains("base-url: ${RAG_AI_CHAT_BASE_URL:http://127.0.0.1:11434/v1}")
                .contains("structured-output-mode: ${RAG_AI_CHAT_STRUCTURED_OUTPUT_MODE:JSON_SCHEMA}");
    }
}
