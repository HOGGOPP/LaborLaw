package com.laborlaw.ragkbdemo.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SafeConfigurationDefaultsTest {

    private static final Path MAIN_CONFIG =
            Path.of("src/main/resources/application.yml");
    private static final Path LOCAL_EXAMPLE =
            Path.of("src/main/resources/application-local.example.yml");

    @Test
    void trackedConfigurationDoesNotContainUnsafeCredentialDefaults() throws IOException {
        String trackedConfiguration = Files.readString(MAIN_CONFIG, StandardCharsets.UTF_8)
                + "\n"
                + Files.readString(LOCAL_EXAMPLE, StandardCharsets.UTF_8);

        List<String> forbiddenValues = List.of(
                "DB_PASSWORD:12181168",
                "OPENAI_API_KEY:demo-key",
                "local-dev-admin-token"
        );

        assertThat(trackedConfiguration)
                .doesNotContain(forbiddenValues.toArray(String[]::new));
    }

    @Test
    void sensitivePropertiesUseEmptyEnvironmentFallbacks() throws IOException {
        String main = Files.readString(MAIN_CONFIG, StandardCharsets.UTF_8);

        assertThat(main)
                .contains("password: ${DB_PASSWORD:}")
                .contains("api-key: ${OPENAI_API_KEY:}")
                .contains("password: ${RAG_AI_ELASTICSEARCH_PASSWORD:}")
                .contains("api-key: ${RAG_AI_EMBEDDING_API_KEY:}")
                .contains("api-key: ${RAG_AI_CHAT_API_KEY:}")
                .contains("accounts: ${ADMIN_ACCOUNTS:}")
                .contains("token: ${ADMIN_API_TOKEN:}");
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
