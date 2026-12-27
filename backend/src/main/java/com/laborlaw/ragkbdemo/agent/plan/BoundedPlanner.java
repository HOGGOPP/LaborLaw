package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentOutcome.FallbackReason;
import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace;
import com.laborlaw.ragkbdemo.agent.api.Planner;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry.Rule;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.laborlaw.ragkbdemo.agent.plan.DefaultAgentRouter.calculation;
import static com.laborlaw.ragkbdemo.agent.plan.DefaultAgentRouter.dateCalculation;
import static com.laborlaw.ragkbdemo.agent.plan.DefaultAgentRouter.normalize;

public final class BoundedPlanner implements Planner {
    @FunctionalInterface
    public interface ProposalSource {
        List<PlanValidator.Proposal> propose(String redactedQuestion, RequestBudget budget);
    }

    public record Planning(AgentPlan plan, FallbackReason reason, List<AgentTrace.Step> steps) { }

    private final PlanValidator validator;
    private final ProposalSource source;

    public BoundedPlanner(PlanValidator validator) {
        this(validator, null);
    }

    public BoundedPlanner(PlanValidator validator, ProposalSource source) {
        this.validator = Objects.requireNonNull(validator);
        this.source = source;
    }

    @Override
    public AgentPlan plan(String redactedQuestion, RequestBudget budget) {
        return planWithTrace(redactedQuestion, budget).plan();
    }

    public Planning planWithTrace(String redactedQuestion, RequestBudget budget) {
        long start = System.nanoTime();
        validator.checkQuestion(redactedQuestion);
        String text = normalize(redactedQuestion);
        List<Topic> topics = topics(text);
        AgentPlan plan = null;
        FallbackReason reason = null;
        if (topics.size() > 1) {
            plan = split(redactedQuestion, text, topics);
            if (topics.size() > validator.limit()) reason = FallbackReason.LIMIT_EXCEEDED;
        } else if (topics.size() == 1 && rule(topics.get(0), text) != null) {
            plan = single(redactedQuestion, rule(topics.get(0), text));
        } else if (source != null && budget.remainingMillis() > 0) {
            try {
                plan = validator.fromModel(source.propose(redactedQuestion, budget));
            } catch (PlanValidator.Refused refused) {
                throw refused;
            } catch (RuntimeException invalid) {
                reason = FallbackReason.PLAN_INVALID;
            }
        }
        if (plan == null) plan = single(redactedQuestion, null);
        AgentTrace.Step step = new AgentTrace.Step(AgentTrace.StepType.PLAN, null, null, null,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        return new Planning(plan, reason, reason == null ? List.of(step) : List.of(step,
                new AgentTrace.Step(AgentTrace.StepType.FALLBACK, null, null, null, 0)));
    }

    private AgentPlan single(String question, Rule rule) {
        return validator.validate(new AgentPlan(List.of(new AgentPlan.Item("i1", question, List.of(), rule))));
    }

    private AgentPlan split(String original, String text, List<Topic> topics) {
        int limit = validator.limit();
        List<AgentPlan.Item> items = new ArrayList<>();
        for (Topic topic : topics) {
            String id = "i" + (items.size() + 1);
            if (topics.size() > limit && items.size() == limit - 1) {
                // The original question consumes the last slot, never a fourth retrieval.
                items.add(new AgentPlan.Item(id, original, List.of(), null));
                break;
            }
            String clause = topic.clause(text);
            Rule rule = rule(topic, text.contains("分别计算") ? text : clause);
            items.add(new AgentPlan.Item(id, topic.queryFor(clause), List.of(), rule));
        }
        return validator.validate(new AgentPlan(items));
    }

    private static Rule rule(Topic topic, String question) {
        if (!calculation(question)) return null;
        return switch (topic) {
            case UNSIGNED -> Rule.ART_82_DIFFERENCE_1_TO_11_MONTHS;
            case DISMISSAL -> {
                if (question.matches("(?i).*N\\s*\\+\\s*1.*")) yield Rule.N_PLUS_ONE;
                if (question.matches("(?i).*(?:违法解除|违法辞退|赔偿金|2N).*")) yield Rule.ART_87_2N;
                yield question.matches(".*(?:经济补偿|补偿金).*") ? Rule.ART_47_N : null;
            }
            case INJURY -> {
                if (!dateCalculation(question)) yield null;
                if (question.matches(".*(?:单位|公司|雇主)(?:(?![不没未]|拒绝|拖延|推诿)[^，,。;；?？]){0,10}(?:申请|申报|报工伤).*")) {
                    yield Rule.INJURY_EMPLOYER_30_DAYS;
                }
                yield question.matches(".*(?:个人|职工|本人|我|近亲属).*") ? Rule.INJURY_INDIVIDUAL_ONE_YEAR : null;
            }
            case ARBITRATION -> dateCalculation(question) ? Rule.LABOR_ARBITRATION_ONE_YEAR : null;
            default -> null;
        };
    }

    static List<Topic> topics(String question) {
        record Match(Topic topic, int start) { }
        List<Match> matches = new ArrayList<>();
        for (Topic topic : Topic.values()) {
            var matcher = topic.pattern.matcher(question);
            if (matcher.find()) matches.add(new Match(topic, matcher.start()));
        }
        matches.sort(Comparator.comparingInt(Match::start));
        return matches.stream().map(Match::topic).toList();
    }

    enum Topic {
        UNSIGNED("(?:未|没|没有|不|拒绝)(?:与我|和我|给我)?签(?:订|署)?(?:书面)?(?:劳动)?合同|[双二]倍工资",
                "未签订书面劳动合同的二倍工资责任及适用条件"),
        DISMISSAL("试用期|辞退|开除|裁员|解雇|解除(?:劳动)?合同|违法解除|经济补偿|赔偿金|(?i:N\\s*\\+\\s*1|2N)",
                "解除劳动合同的条件、经济补偿与违法解除赔偿"),
        SOCIAL("社保|社会保险|养老保险|失业保险|医保", "用人单位缴纳社会保险及补缴义务"),
        INJURY("工伤|因工受伤", "工伤认定申请主体、期限及材料"),
        OVERTIME("加班|延长工作时间", "加班工资支付条件和标准"),
        ARREARS("欠薪|拖欠(?:劳动报酬|工资)|克扣工资|不发工资", "拖欠工资的支付责任和救济"),
        ARBITRATION("仲裁", "劳动争议仲裁申请条件和时效"),
        LEAVE("年休假|年假|产假", "劳动者休假条件和工资待遇"),
        NON_COMPETE("竞业限制|竞业禁止", "竞业限制义务及补偿"),
        MINIMUM_WAGE("最低工资(?:标准)?|社平工资|社会平均工资|地方(?:工资|最低工资)?标准",
                "地方最低工资标准及适用条件");

        private final Pattern pattern;
        private final String query;

        Topic(String expression, String query) {
            this.pattern = Pattern.compile(expression);
            this.query = query;
        }

        String queryFor(String clause) {
            if (this == DISMISSAL && clause.contains("试用期")) {
                return "试用期解除劳动合同的条件、经济补偿与违法解除赔偿";
            }
            if (this == MINIMUM_WAGE) {
                String cleaned = clause.strip().replaceFirst("^(?:另外还?|还有一个|再问|同时还?|以及|并且)[,\\s]*", "");
                return cleaned.isBlank() ? query : cleaned;
            }
            return query;
        }

        String clause(String question) {
            for (String clause : question.split("[;?。\\n]")) {
                if (pattern.matcher(clause).find()) return clause;
            }
            return question;
        }
    }
}
