import { beforeEach, describe, expect, it, vi } from 'vitest'
import http from './http'
import { reviewContract, ContractReviewError } from './contractReview'

vi.mock('./http', () => ({ default: { post: vi.fn() } }))

describe('合同审查请求', () => {
  beforeEach(() => {
    http.post.mockReset()
  })

  it('仅发送冻结字段，每次请求生成独立 ID，保留原样文本', async () => {
    const report = { status: 'COMPLETED' }
    http.post.mockResolvedValue(report)
    const text = '  首行\n次行  '
    await expect(reviewContract({ text, sessionId: 'ignored', fileName: 'ignored' })).resolves.toBe(report)
    expect(http.post).toHaveBeenCalledWith('/api/contracts/review', {
      text, scope: 'EXCERPT', jurisdictionCode: 'CN', clientRequestId: expect.stringMatching(/^\S{1,64}$/)
    }, { timeout: 240000 })
    await reviewContract({ text, scope: 'FULL' })
    const [first, second] = http.post.mock.calls
    expect(second[1].scope).toBe('FULL')
    expect(second[1].clientRequestId).not.toBe(first[1].clientRequestId)
  })

  it.each([
    [404, 'DISABLED', '尚未开启'],
    [400, 'INVALID_REQUEST', '请求无效'],
    [413, 'BODY_TOO_LARGE', '128 KiB'],
    [413, 'TEXT_TOO_LONG', '20,000'],
    [422, 'PRIVACY_BLOCKED', '移除敏感信息'],
    [503, 'INDEX_MISMATCH', '索引版本不匹配'],
    [503, 'SERVICE_UNAVAILABLE', '暂不可用'],
    [504, 'BUDGET_EXCEEDED', '超时'],
    [500, 'INTERNAL_ERROR', '审查失败'],
    [500, '__proto__', '审查失败']
  ])('按 %i %s 提示，不携带原错误、原文或配置', async (status, errorCode, message) => {
    const text = 'private contract'
    http.post.mockRejectedValue({ config: { data: text }, response: { status, data: {
      message: text, data: { errorCode }
    } } })
    const error = await reviewContract({ text }).catch(error => error)
    expect(error).toBeInstanceOf(ContractReviewError)
    expect(error.message).toContain(message)
    expect(error.message).not.toContain(text)
    expect(error).not.toHaveProperty('cause')
    expect(JSON.stringify(error)).toBe('{}')
  })

  it('兼容拦截器业务错误和客户端超时', async () => {
    http.post.mockRejectedValueOnce({ responseBody: { data: { errorCode: 'PRIVACY_BLOCKED' } } })
      .mockRejectedValueOnce({ code: 'ECONNABORTED' })
    await expect(reviewContract({ text: 'x' })).rejects.toThrow('脱敏')
    await expect(reviewContract({ text: 'x' })).rejects.toThrow('超时')
  })
})
