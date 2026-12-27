package com.laborlaw.ragkbdemo.agent.plan;

import com.laborlaw.ragkbdemo.agent.api.AgentTrace.Route;
import com.laborlaw.ragkbdemo.agent.api.Continuation;
import com.laborlaw.ragkbdemo.agent.api.MissingParam;
import com.laborlaw.ragkbdemo.agent.api.RequestBudget;
import com.laborlaw.ragkbdemo.config.AgentProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultAgentRouterTest {
    private final AgentProperties properties = new AgentProperties();
    private final DefaultAgentRouter router = new DefaultAgentRouter(properties);
    private final RequestBudget budget = RequestBudget.start(Duration.ofSeconds(5));
    private final Continuation continuation = new Continuation("01K10000000000000000000000", "i1",
            Map.of(MissingParam.Key.SERVICE_MONTHS, "36"));

    @Test
    void disabledGateWinsEvenForExplicitToolsAndContinuation() {
        assertThat(router.route("未签合同、社保和试用期辞退，帮我算补偿", budget)).isEqualTo(Route.FAST_PATH);
        assertThat(router.route("补充了", budget, continuation)).isEqualTo(Route.FAST_PATH);
        properties.setEnabled(true);
        assertThat(router.route("补充了", budget, continuation)).isEqualTo(Route.AGENT);
        assertThat(router.route("补充了", budget)).isEqualTo(Route.FAST_PATH);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "工伤认定申请时限及所需材料",
            "2026年杭州市区最新月最低工资标准具体是多少元？",
            "离婚时婚前购买的房产如何分割？",
            "劳动争议申请仲裁的时效期间是多久，从哪天起算？",
            "工伤认定申请的法定期限怎么计算？",
            "公司一般应在多少天内申请工伤认定？",
            "签三年固定期限合同时试用期最长几个月？",
            "劳动合同法对未签书面劳动合同的二倍工资是怎么规定的？"
    })
    void simpleFactsAndGeneralTimeLimitsStayFast(String question) {
        properties.setEnabled(true);
        assertThat(router.route(question, budget)).isEqualTo(Route.FAST_PATH);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "未签合同，试用期被辞退，社保也没缴",
            "劳动仲裁和工伤认定的关系是什么？",
            "工资怎么发？还有一个问题，劳动关系怎么证明？",
            "月工资6000元，帮我算一下工作36个月的经济补偿金。",
            "未签书面劳动合同，双倍工资差额应付多少元？",
            "2026年1月2日发生工伤，我最迟何时能申请？",
            "劳动仲裁的截止日是哪天？",
            "计算Ｎ＋１",
            "查一下入职到离职一共多少天，2026-02-01到2026-05-31",
            "我入职一家小公司后一直在异地的办公室工作，前后换了三次岗位，但这几次都是口头通知的，每次通知的人员都不同，我一直把工作交接表保存在邮箱里，后来公司又换了负责人，现在怎么证明我的岗位？"
    })
    void complexCasesAndActualCalculationsUseAgent(String question) {
        properties.setEnabled(true);
        assertThat(router.route(question, budget)).isEqualTo(Route.AGENT);
    }
}
