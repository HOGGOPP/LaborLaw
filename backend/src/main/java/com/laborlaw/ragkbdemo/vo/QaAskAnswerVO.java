package com.laborlaw.ragkbdemo.vo;
import java.util.List;
public record QaAskAnswerVO(String conclusionSummary, List<String> actionSteps, List<String> evidenceChecklist, List<String> cautions, String disclaimer) { }
