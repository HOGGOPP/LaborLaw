import { beforeEach, describe, expect, it, vi } from 'vitest'

const mockedHttp = vi.hoisted(() => ({ post: vi.fn() }))

vi.mock('./http', () => ({ default: mockedHttp }))

import { askQuestion } from './qaAsk'

describe('askQuestion', () => {
  beforeEach(() => {
    mockedHttp.post.mockReset()
  })

  it('sends the session token only when an existing session is used', async () => {
    mockedHttp.post.mockResolvedValue({ status: 'COMPLETED' })

    await askQuestion({
      sessionId: '01K00000000000000000000000',
      clientRequestId: 'request-1',
      question: '未签劳动合同怎么办？',
      jurisdictionCode: 'CN'
    }, 'secret-token')

    expect(mockedHttp.post).toHaveBeenCalledWith('/api/qa/ask',
      expect.objectContaining({ sessionId: '01K00000000000000000000000' }),
      {
        headers: { 'X-QA-Session-Token': 'secret-token' },
        timeout: 240000
      })
  })

  it('omits session credentials for a first question and opts into agent trace', async () => {
    mockedHttp.post.mockResolvedValue({ status: 'COMPLETED' })

    await askQuestion({
      clientRequestId: 'request-1',
      question: '未签劳动合同怎么办？'
    })

    expect(mockedHttp.post).toHaveBeenCalledWith('/api/qa/ask', {
      clientRequestId: 'request-1',
      question: '未签劳动合同怎么办？',
      jurisdictionCode: 'CN',
      supportsAgentTrace: true
    }, { timeout: 240000 })
  })

  it('passes through optional continuation payload without mutating caller params', async () => {
    mockedHttp.post.mockResolvedValue({ status: 'COMPLETED' })
    const params = { unpaid_months: '3', monthly_wage: '8000.50' }

    await askQuestion({
      sessionId: '01K00000000000000000000000',
      clientRequestId: 'request-2',
      question: '请按补充的月份重新计算。',
      continuation: {
        parentAnswerId: '01K10000000000000000000000',
        itemId: 'i2',
        params
      }
    }, 'secret-token')

    const [, body, config] = mockedHttp.post.mock.calls[0]
    expect(body).toEqual({
      sessionId: '01K00000000000000000000000',
      clientRequestId: 'request-2',
      question: '请按补充的月份重新计算。',
      jurisdictionCode: 'CN',
      supportsAgentTrace: true,
      continuation: {
        parentAnswerId: '01K10000000000000000000000',
        itemId: 'i2',
        params: { unpaid_months: '3', monthly_wage: '8000.50' }
      }
    })
    expect(body.continuation.params).not.toBe(params)
    expect(config).toEqual({
      headers: { 'X-QA-Session-Token': 'secret-token' },
      timeout: 240000
    })
  })
})
