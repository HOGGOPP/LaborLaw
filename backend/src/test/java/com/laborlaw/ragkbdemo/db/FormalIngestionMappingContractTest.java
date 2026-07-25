package com.laborlaw.ragkbdemo.db;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.laborlaw.ragkbdemo.entity.KbDocumentVersion;
import com.laborlaw.ragkbdemo.entity.KbIngestionJob;
import com.laborlaw.ragkbdemo.entity.KbLegacyImportLink;
import com.laborlaw.ragkbdemo.mapper.KbDocumentVersionMapper;
import com.laborlaw.ragkbdemo.mapper.KbIngestionJobMapper;
import com.laborlaw.ragkbdemo.mapper.KbLegacyImportLinkMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FormalIngestionMappingContractTest {

    @Test
    void formalIngestionEntitiesMatchFlywayTables() throws Exception {
        assertThat(KbLegacyImportLink.class.getAnnotation(TableName.class).value())
                .isEqualTo("kb_legacy_import_link");
        assertThat(KbDocumentVersion.class.getAnnotation(TableName.class).value())
                .isEqualTo("kb_document_version");
        assertThat(KbIngestionJob.class.getAnnotation(TableName.class).value())
                .isEqualTo("kb_ingestion_job");

        assertThat(KbLegacyImportLink.class.getDeclaredField("legacyDocumentId").getType())
                .isEqualTo(Long.class);
        assertThat(KbDocumentVersion.class.getDeclaredField("contentSha256").getType())
                .isEqualTo(String.class);
        assertThat(KbIngestionJob.class.getDeclaredField("attemptNo").getType())
                .isEqualTo(Integer.class);

        assertThat(BaseMapper.class).isAssignableFrom(KbLegacyImportLinkMapper.class);
        assertThat(BaseMapper.class).isAssignableFrom(KbDocumentVersionMapper.class);
        assertThat(BaseMapper.class).isAssignableFrom(KbIngestionJobMapper.class);
    }
}
