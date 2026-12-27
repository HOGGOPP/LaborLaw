package com.laborlaw.ragkbdemo.db;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.domain.qa.AiGenerationRunStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaAnswerStatus;
import com.laborlaw.ragkbdemo.domain.qa.QaSessionStatus;
import com.laborlaw.ragkbdemo.entity.AiGenerationRun;
import com.laborlaw.ragkbdemo.entity.AiPrompt;
import com.laborlaw.ragkbdemo.entity.AiPromptVersion;
import com.laborlaw.ragkbdemo.entity.QaAnswer;
import com.laborlaw.ragkbdemo.entity.QaAnswerCitation;
import com.laborlaw.ragkbdemo.entity.QaAnswerClaim;
import com.laborlaw.ragkbdemo.entity.QaMessage;
import com.laborlaw.ragkbdemo.entity.QaSession;
import com.laborlaw.ragkbdemo.mapper.AiGenerationRunMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptMapper;
import com.laborlaw.ragkbdemo.mapper.AiPromptVersionMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerClaimMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerMapper;
import com.laborlaw.ragkbdemo.mapper.QaAnswerCitationMapper;
import com.laborlaw.ragkbdemo.mapper.QaMessageMapper;
import com.laborlaw.ragkbdemo.mapper.QaSessionMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class QaPersistenceMappingContractTest {

    @Test
    void mapsAllMainQaTablesAndMappers() {
        assertMapping(QaSession.class, "qa_session", QaSessionMapper.class);
        assertMapping(QaMessage.class, "qa_message", QaMessageMapper.class);
        assertMapping(QaAnswer.class, "qa_answer", QaAnswerMapper.class);
        assertMapping(QaAnswerClaim.class, "qa_answer_claim", QaAnswerClaimMapper.class);
        assertMapping(QaAnswerCitation.class, "qa_answer_citation", QaAnswerCitationMapper.class);
        assertMapping(AiGenerationRun.class, "ai_generation_run", AiGenerationRunMapper.class);
        assertMapping(AiPrompt.class, "ai_prompt", AiPromptMapper.class);
        assertMapperEntityType(AiPromptMapper.class, AiPrompt.class);
        assertMapping(AiPromptVersion.class, "ai_prompt_version", AiPromptVersionMapper.class);
        assertMapperEntityType(AiPromptVersionMapper.class, AiPromptVersion.class);
    }

    @Test
    void mapsRequiredFieldsToExpectedJavaTypes() {
        assertFields(QaSession.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("publicId", String.class),
                Map.entry("accountId", Long.class),
                Map.entry("accessTokenHash", String.class),
                Map.entry("title", String.class),
                Map.entry("sourceChannel", String.class),
                Map.entry("status", String.class),
                Map.entry("lastActiveAt", LocalDateTime.class),
                Map.entry("expiresAt", LocalDateTime.class),
                Map.entry("closedAt", LocalDateTime.class),
                Map.entry("createdAt", LocalDateTime.class),
                Map.entry("updatedAt", LocalDateTime.class)
        ));
        assertFields(QaAnswerClaim.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("answerId", Long.class),
                Map.entry("claimNo", Integer.class),
                Map.entry("claimType", String.class),
                Map.entry("claimText", String.class),
                Map.entry("supportStatus", String.class),
                Map.entry("sortOrder", Integer.class),
                Map.entry("createdAt", LocalDateTime.class)
        ));
        assertFields(AiGenerationRun.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("runKey", String.class),
                Map.entry("sessionId", Long.class),
                Map.entry("questionMessageId", Long.class),
                Map.entry("answerId", Long.class),
                Map.entry("promptVersionId", Long.class),
                Map.entry("modelProvider", String.class),
                Map.entry("modelName", String.class),
                Map.entry("status", String.class),
                Map.entry("retrievalTrace", String.class),
                Map.entry("retrievedChunkCount", Integer.class),
                Map.entry("inputTokens", Integer.class),
                Map.entry("outputTokens", Integer.class),
                Map.entry("latencyMs", Integer.class),
                Map.entry("startedAt", LocalDateTime.class),
                Map.entry("finishedAt", LocalDateTime.class),
                Map.entry("errorCode", String.class),
                Map.entry("errorMessage", String.class)
        ));
        assertThat(fieldType(QaAnswer.class, "citationCoverage")).isEqualTo(BigDecimal.class);
        assertFields(QaAnswer.class, Map.of(
                "publicId", String.class,
                "agentTrace", String.class
        ));
        assertFields(AiPrompt.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("promptCode", String.class),
                Map.entry("status", String.class),
                Map.entry("currentVersionId", Long.class)
        ));
        assertFields(AiPromptVersion.class, Map.ofEntries(
                Map.entry("id", Long.class),
                Map.entry("promptId", Long.class),
                Map.entry("versionNo", String.class),
                Map.entry("templateText", String.class),
                Map.entry("variablesSchema", String.class),
                Map.entry("modelParameters", String.class),
                Map.entry("status", String.class)
        ));
    }

    @Test
    void exposesCompletePersistedStatusSets() {
        assertThat(Set.of(QaSessionStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder("ACTIVE", "CLOSED", "EXPIRED");
        assertThat(Set.of(QaAnswerStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder(
                        "GENERATING", "COMPLETED", "REFUSED", "INSUFFICIENT", "FAILED");
        assertThat(Set.of(AiGenerationRunStatus.values()))
                .extracting(Enum::name)
                .containsExactlyInAnyOrder("RUNNING", "SUCCEEDED", "FAILED", "CANCELED");
    }

    private static void assertMapping(
            Class<?> entityType,
            String tableName,
            Class<?> mapperType
    ) {
        assertThat(entityType.getAnnotation(TableName.class).value()).isEqualTo(tableName);
        assertThat(BaseMapper.class).isAssignableFrom(mapperType);
    }

    private static void assertMapperEntityType(Class<?> mapperType, Class<?> entityType) {
        ParameterizedType baseMapperType = Arrays.stream(mapperType.getGenericInterfaces())
                .filter(ParameterizedType.class::isInstance)
                .map(ParameterizedType.class::cast)
                .filter(type -> type.getRawType().equals(BaseMapper.class))
                .findFirst()
                .orElseThrow(() -> new AssertionError(mapperType.getSimpleName() + " must extend BaseMapper<T>"));

        Type[] typeArguments = baseMapperType.getActualTypeArguments();
        assertThat(typeArguments).containsExactly(entityType);
    }

    private static void assertFields(Class<?> type, Map<String, Class<?>> expected) {
        expected.forEach((name, fieldType) ->
                assertThat(fieldType(type, name))
                        .as("%s.%s", type.getSimpleName(), name)
                        .isEqualTo(fieldType));
    }

    private static Class<?> fieldType(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            return field.getType();
        } catch (NoSuchFieldException ex) {
            throw new AssertionError(type.getSimpleName() + "." + name + " is missing", ex);
        }
    }
}
