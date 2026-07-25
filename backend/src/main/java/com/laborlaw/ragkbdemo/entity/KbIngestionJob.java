package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("kb_ingestion_job")
public class KbIngestionJob {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String jobKey;
    private Long documentVersionId;
    private String jobType;
    private String status;
    private Integer attemptNo;
    private String idempotencyKey;
    private String parserName;
    private String chunkStrategy;
    private Integer chunkSize;
    private Integer chunkOverlap;
    private String esIndexName;
    private Integer chunksTotal;
    private Integer chunksIndexed;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String errorCode;
    private String errorMessage;
    private Long createdBy;
    private LocalDateTime createdAt;
}
