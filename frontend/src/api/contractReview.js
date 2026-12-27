import http from './http'

const messages = {
  DISABLED: '合同审查功能尚未开启。',
  INVALID_REQUEST: '合同审查请求无效，请检查合同文本和审查范围。',
  BODY_TOO_LARGE: '请求体超过 128 KiB，请缩短文本后重试。',
  TEXT_TOO_LONG: '合同文本超过 20,000 个字符，请缩短后重试。',
  PRIVACY_BLOCKED: '无法确认脱敏安全，请移除敏感信息后重试。',
  INDEX_MISMATCH: '合同审查索引版本不匹配，请联系管理员。',
  SERVICE_UNAVAILABLE: '合同审查服务暂不可用，请稍后重试。',
  BUDGET_EXCEEDED: '合同审查超时，请稍后重试或改用较短的片段。',
  INTERNAL_ERROR: '合同审查失败，请稍后重试。'
}

export class ContractReviewError extends Error {
  constructor(code) {
    const known = typeof code === 'string' && Object.hasOwn(messages, code)
    super(known ? messages[code] : messages.INTERNAL_ERROR)
  }
}

export async function reviewContract({ text, scope = 'EXCERPT' }, signal) {
  const body = { clientRequestId: crypto.randomUUID(), text, scope, jurisdictionCode: 'CN' }
  try {
    return await http.post('/api/contracts/review', body, {
      timeout: 240000,
      ...(signal && { signal })
    })
  } catch (error) {
    // HTTP 错误与公共拦截器解包的业务错误都可能携带原文。只传播固定的本地提示。
    const code = error?.response?.data?.data?.errorCode ?? error?.responseBody?.data?.errorCode
    const timeout = ['ECONNABORTED', 'ETIMEDOUT'].includes(error?.code)
    throw new ContractReviewError(code ?? (timeout ? 'BUDGET_EXCEEDED' : 'INTERNAL_ERROR'))
  }
}
