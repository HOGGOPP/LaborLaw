package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("kb_legacy_import_link")
public class KbLegacyImportLink {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long legacyDocumentId;
    private Long documentId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
