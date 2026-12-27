package com.laborlaw.ragkbdemo.agent.api;

import com.laborlaw.ragkbdemo.domain.qa.QaAskPreparation;

import java.time.LocalDate;

@FunctionalInterface
public interface PlanExecutor {
    AgentOutcome execute(AgentPlan plan, QaAskPreparation preparation, String jurisdictionCode,
                         LocalDate asOfDate, RequestBudget budget);
}
