package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("ai_prompt")
public class AiPrompt {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String promptCode;
    private String status;
    private Long currentVersionId;
}
