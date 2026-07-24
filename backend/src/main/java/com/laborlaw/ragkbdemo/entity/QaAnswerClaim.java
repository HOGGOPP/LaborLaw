package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("qa_answer_claim")
public class QaAnswerClaim {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long answerId;
    private Integer claimNo;
    private String claimType;
    private String claimText;
    private String supportStatus;
    private Integer sortOrder;
    private LocalDateTime createdAt;
}
