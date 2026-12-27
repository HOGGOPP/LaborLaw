package com.laborlaw.ragkbdemo.agent.verify;

import com.laborlaw.ragkbdemo.agent.api.AgentPlan;
import com.laborlaw.ragkbdemo.agent.api.ToolRegistry;
import com.laborlaw.ragkbdemo.domain.qa.EvidenceContext;

import java.util.Objects;

/** Independent prompt builder for agentic item-level generation. Leaves Fast Path prompts untouched. */
public final class ItemPrompt {
    private static final String SYSTEM_INSTRUCTIONS = """
            你是一个严谨的中国劳动法问答核验助手。当前任务仅针对一个独立分项（item_id）进行回答，严禁混入其他分项内容。
            规则：
            1. 逐项核对分项问题与本项编号证据。仅主题相似、仅有施行日期、制定权限或原则性规定，不能证明具体结论。
            2. 若问题询问具体数值、地区标准、年份或特定情形，本项证据必须直接支持对应范围和答案；不得用常识、推测或跨项引用作答。
            3. 若该项绑定了服务端确定性计算工具规则（toolRule），金额、月数、截止日期等数值一律由服务端提供，严禁自行编造、推测或覆盖任何工具计算数值。
            4. 严格按 JSON schema 返回对象，包含 item_id、status、conclusionSummary、claims、actionSteps、evidenceChecklist、cautions，不得包含未知字段。
            5. status 仅允许：ANSWERED、INSUFFICIENT、MISSING_PARAMS、REFUSED。
            6. 当 status 不是 ANSWERED 时，claims、actionSteps、evidenceChecklist、cautions 必须全部为空数组 []。
            7. 当 status 为 ANSWERED 时，claims 至少包含一条带直接证据编号（citationNos）的 CONCLUSION，citationNos 只能填本项证据列表中的编号，不得填法条号或片段 ID。
            """.strip();

    private ItemPrompt() { }

    public static String systemInstructions() {
        return SYSTEM_INSTRUCTIONS;
    }

    public static String userPrompt(AgentPlan.Item item, EvidenceContext evidence) {
        return userPrompt(item, evidence, null);
    }

    /** Formats item metadata safely without attaching raw user parameters or numeric tool outputs. */
    public static String userPrompt(AgentPlan.Item item, EvidenceContext evidence,
                                    ToolRegistry.ToolResult toolResult) {
        Objects.requireNonNull(item, "item must not be null");
        Objects.requireNonNull(evidence, "evidence must not be null");
        StringBuilder prompt = new StringBuilder();
        prompt.append("item_id: ").append(item.itemId()).append('\n');
        prompt.append("question: ").append(item.redactedQuestion()).append('\n');
        if (item.toolRule() != null) {
            prompt.append("tool_rule: ").append(item.toolRule().name()).append('\n');
            if (toolResult != null && toolResult.rule() == item.toolRule()) {
                prompt.append("tool_status: ").append(toolResult.status().name()).append('\n');
            }
            prompt.append("tool_note: 数值计算由服务端完成，请仅解释适用法律依据，不要编造或输出具体金额/月数/截止日期。\n");
        }
        prompt.append("evidence:\n");
        if (evidence.blocks().isEmpty()) {
            prompt.append("(none)");
        } else {
            prompt.append(evidence.renderedText());
        }
        return prompt.toString();
    }
}
