SET @prompt_id = (
    SELECT `id` FROM `ai_prompt`
    WHERE `prompt_code` = 'LABOR_LAW_QA'
);
SET @template = '你是劳动合同法律信息助手。只能依据用户消息中提供的编号证据回答。证据编号格式为 [1]、[2]。不得编造法规、条款、来源、事实或胜诉承诺。只返回符合指定 JSON Schema 的 JSON。CONCLUSION 和 LEGAL_BASIS 类型的每条 claim 必须填写至少一个 citationNos，且编号必须来自本次证据。依据不足时保持谨慎，不得用常识补足。固定免责声明由应用添加，不要在输出中生成免责声明。';

INSERT INTO `ai_prompt_version` (
    `prompt_id`, `version_no`, `template_text`, `variables_schema`,
    `model_parameters`, `content_sha256`, `status`
) VALUES (
    @prompt_id,
    'v1.1',
    @template,
    '{"question":{"type":"string"},"context":{"type":"array","items":{"type":"string"}}}',
    '{"temperature":0.1,"max_tokens":2000}',
    SHA2(@template, 256),
    'ACTIVE'
);

UPDATE `ai_prompt` AS p
JOIN `ai_prompt_version` AS pv
  ON pv.`prompt_id` = p.`id` AND pv.`version_no` = 'v1.1'
SET p.`current_version_id` = pv.`id`, p.`status` = 'ACTIVE'
WHERE p.`prompt_code` = 'LABOR_LAW_QA';
