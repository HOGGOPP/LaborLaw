package com.laborlaw.ragkbdemo.vo;

import java.time.LocalDateTime;
import java.util.List;

public record QaSessionHistoryItemVO(
        String answerId,
        int sequenceNo,
        String question,
        String status,
        QaAskAnswerVO answer,
        List<QaSessionHistoryCitationVO> citations,
        boolean degraded,
        String diagnosticCode,
        LocalDateTime createdAt,
        LocalDateTime completedAt
) { }