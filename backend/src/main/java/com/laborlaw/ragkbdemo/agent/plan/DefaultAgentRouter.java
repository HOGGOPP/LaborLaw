package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentRouter;
import com.laborlaw.ragkbdemo.agent.api.AgentTrace.Route;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.AgentProperties;

import java.text.Normalizer;
import java.util.Objects;
import java.util.regex.Pattern;

/** Local classification only. The caller owns authentication, policy and the shared clock. */
public final class DefaultAgentRouter implements AgentRouter {
    private static final int LONG_CASE = 80;
    private static final Pattern MULTIPLE = Pattern.compile(
            "[?;]\\s*[^?;\\s]|另外还?|还有一个|再问|分别|一是.+二是|同时(?:还|要求|主张)|以及如何|并且如何");
    private static final Pattern CALCULATE = Pattern.compile(
            "(?:请|帮我|给我|具体|重新|分别)(?:算|计算|核算|测算)|算一下|算一算|算出|算算|核算|测算|计算.{0,12}(?:金额|数额|差额|工资|赔偿|补偿|日期|天数|(?i:N\\s*\\+\\s*1|2N))|"
            + "(?:赔偿|补偿|赔|补|双倍工资|二倍工资|加班费|差额|能拿|应得|能得|应付).{0,6}(?:多少钱|多少元|多少万|多少$|多少[?。])|"
            + "(?:工资|补偿|赔偿|加班费|差额).{0,8}(?:怎么算|如何计算|怎么计算|算多少)|(?:金额|数额)是多少");
    private static final Pattern DATE = Pattern.compile(
            "(?:\\d{4}[-/.年])?\\d{1,2}[-/.月]\\d{1,2}(?:日|号)?|昨天|今天|上个月");
    private static final Pattern DEADLINE = Pattern.compile(
            "(?:截止|到期|最迟|最晚|截至).{0,10}(?:哪天|哪一天|几号|几月几日|日期)|"
            + "(?:哪天|哪一天|几号|几月几日).{0,6}(?:截止|到期)|计算.{0,8}(?:截止日|到期日)");
    private static final Pattern TIMING = Pattern.compile(
            "截止|到期|最迟|最晚|何时|什么时候|期限|还剩|时效|过期|超期|来得及|多少天|几天");

    private final AgentProperties properties;

    public DefaultAgentRouter(AgentProperties properties) {
        this.properties = Objects.requireNonNull(properties);
    }

    @Override
    public Route route(String redactedQuestion, RequestBudget budget) {
        return route(redactedQuestion, budget, null);
    }

    /** Only pass a continuation already authorized against the parent answer and its outstanding keys. */
    public Route route(String redactedQuestion, RequestBudget budget, Continuation authorizedContinuation) {
        if (!properties.isEnabled()) return Route.FAST_PATH;
        if (authorizedContinuation != null) return Route.AGENT;
        String question = normalize(redactedQuestion);
        if (question.codePointCount(0, question.length()) >= LONG_CASE
                || MULTIPLE.matcher(question).find() || calculation(question)
                || BoundedPlanner.topics(question).size() > 1) {
            return Route.AGENT;
        }
        return Route.FAST_PATH;
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
    }

    static boolean calculation(String question) {
        return CALCULATE.matcher(question).find() || dateCalculation(question);
    }

    static boolean dateCalculation(String question) {
        return DEADLINE.matcher(question).find()
                || DATE.matcher(question).find() && TIMING.matcher(question).find();
    }
}
