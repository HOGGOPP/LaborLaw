package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("ai_generation_run")
public class AiGenerationRun {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String runKey;
    private Long sessionId;
    private Long questionMessageId;
    private Long answerId;
    private Long promptVersionId;
    private String modelProvider;
    private String modelName;
    private String status;
    private String retrievalTrace;
    private Integer retrievedChunkCount;
    private Integer inputTokens;
    private Integer outputTokens;
    private Integer latencyMs;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private String errorCode;
    private String errorMessage;
}
