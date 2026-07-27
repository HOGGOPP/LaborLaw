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
        timeout: 210000
      })
  })

  it('omits session credentials for a first question', async () => {
    mockedHttp.post.mockResolvedValue({ status: 'COMPLETED' })

    await askQuestion({
      clientRequestId: 'request-1',
      question: '未签劳动合同怎么办？'
    })

    expect(mockedHttp.post).toHaveBeenCalledWith('/api/qa/ask', {
      clientRequestId: 'request-1',
      question: '未签劳动合同怎么办？',
      jurisdictionCode: 'CN'
    }, { timeout: 210000 })
  })
})
