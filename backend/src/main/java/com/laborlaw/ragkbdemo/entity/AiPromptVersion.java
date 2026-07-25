package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("ai_prompt_version")
public class AiPromptVersion {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long promptId;
    private String versionNo;
    private String templateText;
    private String variablesSchema;
    private String modelParameters;
    private String status;
}
