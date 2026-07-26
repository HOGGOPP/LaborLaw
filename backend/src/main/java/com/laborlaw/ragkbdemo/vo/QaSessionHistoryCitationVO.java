package com.laborlaw.ragkbdemo.vo;

import java.math.BigDecimal;

public record QaSessionHistoryCitationVO(
        int citationNo,
        String sourceTitle,
        String sourceLabel,
        String section,
        String articleNo,
        String quote,
        String sourceUrl,
        BigDecimal relevanceScore
) { }