package com.laborlaw.ragkbdemo.vo;
import java.math.BigDecimal;
public record QaAskCitationVO(int citationNo, long chunkRefId, long documentVersionId, String sourceTitle, String sourceLabel, String section, String articleNo, String quote, String sourceUrl, BigDecimal relevanceScore) { }
