package com.laborlaw.ragkbdemo.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("kb_document_version")
public class KbDocumentVersion {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long documentId;
    private String versionNo;
    private Long fileObjectId;
    private String documentNumber;
    private String sourceUrl;
    private LocalDate publishedDate;
    private LocalDate effectiveDate;
    private LocalDate expiryDate;
    private String validityStatus;
    private String reviewStatus;
    private String contentSha256;
    private String languageCode;
    private Long createdBy;
    private Long reviewedBy;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
}
