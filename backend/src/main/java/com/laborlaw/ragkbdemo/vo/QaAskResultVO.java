package com.laborlaw.ragkbdemo.vo;
import java.util.List;
public record QaAskResultVO(String sessionId, String sessionToken, String answerId, String status, QaAskAnswerVO answer, List<QaAskCitationVO> citations, boolean degraded, String diagnosticCode) { }
