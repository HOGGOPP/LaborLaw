-- Complete cross-domain relationships after all referenced tables exist.

ALTER TABLE `kb_document`
    ADD CONSTRAINT `fk_doc_current_version`
    FOREIGN KEY (`current_version_id`, `id`)
    REFERENCES `kb_document_version` (`id`, `document_id`)
    ON DELETE RESTRICT;

ALTER TABLE `ai_prompt`
    ADD CONSTRAINT `fk_prompt_current_version`
    FOREIGN KEY (`current_version_id`, `id`)
    REFERENCES `ai_prompt_version` (`id`, `prompt_id`)
    ON DELETE RESTRICT;

ALTER TABLE `qa_answer_citation`
    ADD CONSTRAINT `fk_citation_chunk`
    FOREIGN KEY (`chunk_ref_id`, `document_version_id`)
    REFERENCES `kb_chunk_ref` (`id`, `document_version_id`)
    ON DELETE RESTRICT;

INSERT INTO `qa_topic`
    (`topic_code`, `topic_name`, `answer_strategy`, `sort_order`, `enabled`, `description`)
VALUES
    ('CONTRACT_SIGN', '合同签订', 'STANDARD', 1, TRUE, '劳动合同签订相关咨询'),
    ('PROBATION', '试用期', 'STANDARD', 2, TRUE, '试用期相关规定咨询'),
    ('WAGE_PAYMENT', '工资支付', 'STANDARD', 3, TRUE, '工资支付相关咨询'),
    ('OVERTIME', '加班工资', 'STANDARD', 4, TRUE, '加班工资计算相关咨询'),
    ('REST_LEAVE', '休息休假', 'STANDARD', 5, TRUE, '休息休假相关咨询'),
    ('SOCIAL_SECURITY', '社保', 'STANDARD', 6, TRUE, '社会保险相关咨询'),
    ('TERMINATION', '解除/终止劳动合同', 'STANDARD', 7, TRUE, '劳动合同解除与终止咨询'),
    ('ECONOMIC_COMPENSATION', '经济补偿', 'STANDARD', 8, TRUE, '经济补偿金相关咨询'),
    ('LABOR_ARBITRATION', '劳动仲裁', 'PROCESS', 9, TRUE, '劳动仲裁流程咨询'),
    ('EVIDENCE_PREPARATION', '证据准备', 'PROCESS', 10, TRUE, '维权证据准备咨询');

INSERT INTO `ai_prompt` (`prompt_code`, `prompt_name`, `purpose`, `status`)
VALUES ('LABOR_LAW_QA', '劳动合同法律问答', '劳动合同法律问题智能问答', 'DRAFT');

SET @prompt_id = (
    SELECT `id`
    FROM `ai_prompt`
    WHERE `prompt_code` = 'LABOR_LAW_QA'
);

INSERT INTO `ai_prompt_version` (
    `prompt_id`,
    `version_no`,
    `template_text`,
    `variables_schema`,
    `model_parameters`,
    `content_sha256`,
    `status`
) VALUES (
    @prompt_id,
    'v1.0',
    '你是一位专业的劳动合同法律助手。请根据以下检索到的法律依据，回答用户的问题。

## 检索到的法律依据：
{{context}}

## 用户问题：
{{question}}

## 回答要求：
请严格按照以下结构回答，每个部分都要有实质内容：

### 1. 结论摘要
用1-2句话给出简明判断。如果依据不足，请明确说明。

### 2. 法律依据
列出相关的法律法规、司法解释或政策文件，注明具体条款号。格式：[法规名称] 第X条。

### 3. 维权流程
按时间顺序列出具体操作步骤：
- 第一步：与用人单位协商沟通
- 第二步：保存相关证据
- 第三步：向劳动保障监察部门投诉举报
- 第四步：申请劳动仲裁
- 第五步：向人民法院提起诉讼（如需要）

### 4. 证据清单
列出需要准备的材料，包括但不限于：劳动合同、工资流水、考勤记录、聊天记录、加班通知、工作成果、社保缴纳记录等。

### 5. 注意事项
提示：仲裁时效（劳动争议一般为1年）、证据真实性要求、地方政策差异、复杂案件建议咨询专业律师。

## 重要限制：
1. 如果检索内容不足以支撑确定性结论，必须在结论摘要中明确告知用户"依据不足，建议咨询专业律师"
2. 不得编造法律条款或给出确定性胜诉承诺
3. 用户补充参考（如有）仅供辅助参考，不得作为法律结论的唯一依据

请开始回答：',
    '{"question": {"type": "string", "description": "用户提出的法律问题"}, "context": {"type": "string", "description": "从知识库检索到的相关法律依据片段，按相关性排序"}}',
    '{"temperature": 0.3, "max_tokens": 2000, "top_p": 0.9, "frequency_penalty": 0.1, "presence_penalty": 0.1}',
    SHA2('v1.0提示词模板', 256),
    'ACTIVE'
);

UPDATE `ai_prompt` AS p
JOIN `ai_prompt_version` AS pv
  ON pv.`prompt_id` = p.`id`
 AND pv.`version_no` = 'v1.0'
SET p.`current_version_id` = pv.`id`,
    p.`status` = 'ACTIVE'
WHERE p.`prompt_code` = 'LABOR_LAW_QA';
