import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import http from '../api/http'
import { clearQaSession, loadQaSession, saveQaSession, startNewQaSession } from './sessionStore'
import { useQaConversation } from './useQaConversation'

const SESSION_ID = '01K00000000000000000000000'
const ANSWER_ID = '01K10000000000000000000000'
const TOKEN = 'session-secret'

function completedAnswer() {
  return { conclusionSummary: '可以主张权利。' }
}

function makeStore(session = null) {
  let current = session
  let archived = session ? [session] : []
  const remember = value => {
    archived = [value, ...archived.filter(item => item.sessionId !== value.sessionId)]
  }
  return {
    loadQaSession: vi.fn(() => current),
    listQaSessions: vi.fn(() => archived),
    saveQaSession: vi.fn(value => {
      current = value
      remember(value)
    }),
    archiveQaSession: vi.fn(remember),
    startNewQaSession: vi.fn(() => { current = null }),
    clearQaSession: vi.fn(() => {
      if (current) {
        archived = archived.filter(item => item.sessionId !== current.sessionId)
      }
      current = null
    })
  }
}

function deferred() {
  let resolve
  let reject
  const promise = new Promise((onResolve, onReject) => {
    resolve = onResolve
    reject = onReject
  })
  return { promise, resolve, reject }
}

function sequentialRequestIds() {
  let next = 0
  return vi.fn(() => `browser-request-${++next}`)
}
function makeConversation(api, sessionStore = makeStore(), options = {}) {
  return useQaConversation({
    api,
    sessionStore,
    pollIntervalMs: 10,
    pollTimeoutMs: 30,
    createRequestId: sequentialRequestIds(),
    ...options
  })
}

describe('useQaConversation', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    sessionStorage.clear()
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('saves credentials issued for a first question', async () => {
    const api = {
      askQuestion: vi.fn().mockResolvedValue({
        status: 'COMPLETED', sessionId: SESSION_ID, sessionToken: TOKEN,
        answerId: ANSWER_ID, answer: completedAnswer(), citations: []
      })
    }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    await conversation.submit('未签劳动合同怎么办？')

    expect(api.askQuestion).toHaveBeenCalledWith(expect.objectContaining({
      clientRequestId: 'browser-request-1', question: '未签劳动合同怎么办？'
    }), undefined)
    expect(api.askQuestion.mock.calls[0][0]).not.toHaveProperty('sessionId')
    expect(store.saveQaSession).toHaveBeenCalledWith({ sessionId: SESSION_ID, sessionToken: TOKEN })
    expect(conversation.state.phase).toBe('completed')
  })

  it('waits for a slow first response before retrying with the issued session', async () => {
    const store = makeStore()
    const post = vi.spyOn(http, 'post').mockImplementation(
      (_url, _body, config = {}) => new Promise((resolve, reject) => {
        setTimeout(() => {
          if ((config.timeout ?? 8000) < 9000) {
            reject({ code: 'ECONNABORTED' })
            return
          }
          resolve(post.mock.calls.length === 1
            ? {
                status: 'COMPLETED',
                sessionId: SESSION_ID,
                sessionToken: TOKEN,
                answerId: ANSWER_ID,
                answer: completedAnswer(),
                citations: []
              }
            : {
                status: 'COMPLETED',
                sessionId: SESSION_ID,
                answerId: ANSWER_ID,
                answer: completedAnswer(),
                citations: []
              })
        }, 9000)
      })
    )
    const createRequestId = sequentialRequestIds()
    const conversation = useQaConversation({
      sessionStore: store,
      createRequestId
    })

    const firstRequest = conversation.submit('slow first question')
    await vi.advanceTimersByTimeAsync(9000)
    await firstRequest
    const retry = conversation.retry()
    await vi.advanceTimersByTimeAsync(9000)
    await retry

    expect(conversation.state.phase).toBe('completed')
    expect(store.saveQaSession).toHaveBeenCalledWith({
      sessionId: SESSION_ID,
      sessionToken: TOKEN
    })
    expect(post.mock.calls[1][1].clientRequestId)
      .toBe(post.mock.calls[0][1].clientRequestId)
    expect(post.mock.calls[1][1].sessionId).toBe(SESSION_ID)
    expect(post.mock.calls[1][2].headers)
      .toEqual({ 'X-QA-Session-Token': TOKEN })
    expect(createRequestId).toHaveBeenCalledTimes(1)
  })

  it('uses saved credentials for a follow-up', async () => {
    const api = {
      askQuestion: vi.fn().mockResolvedValue({
        status: 'COMPLETED', sessionId: SESSION_ID,
        answerId: ANSWER_ID, answer: completedAnswer(), citations: []
      })
    }
    const conversation = makeConversation(api, makeStore({ sessionId: SESSION_ID, sessionToken: TOKEN }))

    await conversation.submit('证据应当如何准备？')

    expect(api.askQuestion).toHaveBeenCalledWith(expect.objectContaining({ sessionId: SESSION_ID }), TOKEN)
  })

  it('polls GENERATING with the same idempotency key', async () => {
    const api = { askQuestion: vi.fn()
      .mockResolvedValueOnce({ status: 'GENERATING', sessionId: SESSION_ID, sessionToken: TOKEN, answerId: ANSWER_ID })
      .mockResolvedValueOnce({ status: 'COMPLETED', sessionId: SESSION_ID, answerId: ANSWER_ID, answer: completedAnswer(), citations: [] }) }
    const conversation = makeConversation(api)

    const promise = conversation.submit('未签合同怎么办？')
    await vi.advanceTimersByTimeAsync(10)
    await promise

    expect(api.askQuestion.mock.calls[1][0].clientRequestId)
      .toBe(api.askQuestion.mock.calls[0][0].clientRequestId)
    expect(api.askQuestion).toHaveBeenLastCalledWith(expect.objectContaining({ sessionId: SESSION_ID }), TOKEN)
    expect(conversation.state.phase).toBe('completed')
  })

  it('stops polling when the configured deadline is reached', async () => {
    const api = { askQuestion: vi.fn().mockResolvedValue({
      status: 'GENERATING', sessionId: SESSION_ID, sessionToken: TOKEN, answerId: ANSWER_ID
    }) }
    const conversation = makeConversation(api, makeStore(), { pollTimeoutMs: 25 })

    const promise = conversation.submit('未签合同怎么办？')
    await vi.advanceTimersByTimeAsync(25)
    await promise

    expect(api.askQuestion).toHaveBeenCalledTimes(3)
    expect(conversation.state.phase).toBe('failed')
    expect(conversation.state.error.message).toBe('QA generation timed out')
  })

  it.each([401, 403])('clears the QA session on a %i response', async status => {
    const api = { askQuestion: vi.fn().mockRejectedValue({ response: { status } }) }
    const store = makeStore({ sessionId: SESSION_ID, sessionToken: TOKEN })
    const conversation = makeConversation(api, store)

    await conversation.submit('证据应当如何准备？')

    expect(store.clearQaSession).toHaveBeenCalledTimes(1)
    expect(conversation.state.phase).toBe('failed')
  })

  it('keeps a new session when a stale 401 rejection arrives', async () => {
    const oldRequest = deferred()
    const api = { askQuestion: vi.fn()
      .mockImplementationOnce(() => oldRequest.promise)
      .mockResolvedValueOnce({
        status: 'COMPLETED', sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret',
        answerId: ANSWER_ID, answer: completedAnswer(), citations: []
      }) }
    const store = makeStore({ sessionId: SESSION_ID, sessionToken: TOKEN })
    const conversation = makeConversation(api, store)

    const oldSubmission = conversation.submit('old question')
    conversation.newSession()
    await conversation.submit('new question')
    oldRequest.reject({ response: { status: 401 } })
    await oldSubmission

    expect(api.askQuestion.mock.calls.map(call => call[0].clientRequestId)).toEqual(['browser-request-1', 'browser-request-2'])
    expect(store.loadQaSession()).toEqual({ sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' })
    expect(store.startNewQaSession).toHaveBeenCalledTimes(1)
    expect(store.clearQaSession).not.toHaveBeenCalled()
    expect(conversation.state.phase).toBe('completed')
  })

  it('archives credentials from a stale resolved request without replacing the active session', async () => {
    const oldRequest = deferred()
    const api = { askQuestion: vi.fn()
      .mockImplementationOnce(() => oldRequest.promise)
      .mockResolvedValueOnce({
        status: 'COMPLETED', sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret',
        answerId: ANSWER_ID, answer: completedAnswer(), citations: []
      }) }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    const oldSubmission = conversation.submit('old question')
    conversation.newSession()
    await conversation.submit('new question')
    oldRequest.resolve({
      status: 'COMPLETED', sessionId: SESSION_ID, sessionToken: TOKEN,
      answerId: ANSWER_ID, answer: completedAnswer(), citations: []
    })
    await oldSubmission

    expect(store.saveQaSession).toHaveBeenCalledTimes(1)
    expect(store.archiveQaSession).toHaveBeenCalledWith({
      sessionId: SESSION_ID,
      sessionToken: TOKEN
    })
    expect(store.loadQaSession()).toEqual({ sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' })
    expect(store.listQaSessions()).toEqual([
      { sessionId: SESSION_ID, sessionToken: TOKEN },
      { sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' }
    ])
  })

  it('archives a first response that finishes after the user starts a new session', async () => {
    const oldRequest = deferred()
    const api = { askQuestion: vi.fn(() => oldRequest.promise) }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    const oldSubmission = conversation.submit('old question')
    conversation.newSession()
    oldRequest.resolve({
      status: 'COMPLETED', sessionId: SESSION_ID, sessionToken: TOKEN,
      answerId: ANSWER_ID, answer: completedAnswer(), citations: []
    })
    await oldSubmission

    expect(store.loadQaSession()).toBeNull()
    expect(store.archiveQaSession).toHaveBeenCalledWith({
      sessionId: SESSION_ID,
      sessionToken: TOKEN
    })
    expect(store.listQaSessions()).toEqual([
      { sessionId: SESSION_ID, sessionToken: TOKEN }
    ])
    expect(conversation.state.phase).toBe('idle')
  })

  it('uses the safe FAILED payload from a non-2xx backend response', async () => {
    const failedResult = {
      status: 'FAILED', sessionId: SESSION_ID, sessionToken: TOKEN,
      answerId: ANSWER_ID, diagnosticCode: 'QA_PERSISTENCE', answer: completedAnswer(), citations: []
    }
    const api = { askQuestion: vi.fn().mockRejectedValue({
      response: { status: 503, data: { code: 503, data: failedResult } }
    }) }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    await conversation.submit('question')

    expect(store.saveQaSession).toHaveBeenCalledWith({ sessionId: SESSION_ID, sessionToken: TOKEN })
    expect(conversation.state).toMatchObject({ phase: 'failed', result: failedResult })
    expect(conversation.state.error.message).toBe('QA_PERSISTENCE')
  })
  it('starts a fresh generation after a confirmed terminal chat failure', async () => {
    const api = { askQuestion: vi.fn()
      .mockRejectedValueOnce({ response: { status: 503, data: { data: {
        status: 'FAILED', diagnosticCode: 'CHAT_TIMEOUT', sessionId: SESSION_ID,
        sessionToken: TOKEN, answerId: ANSWER_ID
      } } } })
      .mockResolvedValueOnce({ status: 'COMPLETED', sessionId: SESSION_ID, answer: completedAnswer() }) }
    const conversation = makeConversation(api, makeStore(), { createRequestId: sequentialRequestIds() })
    await conversation.submit('测试问题')
    await conversation.retry()
    expect(api.askQuestion.mock.calls[1][0].clientRequestId)
      .not.toBe(api.askQuestion.mock.calls[0][0].clientRequestId)
    expect(api.askQuestion).toHaveBeenLastCalledWith(expect.objectContaining({ sessionId: SESSION_ID }), TOKEN)
  })

  it('reuses the failed request id for manual retry', async () => {
    const api = { askQuestion: vi.fn()
      .mockRejectedValueOnce({ response: { status: 503, data: { code: 503, data: { status: 'FAILED', sessionId: SESSION_ID, sessionToken: TOKEN, answerId: ANSWER_ID } } } })
      .mockResolvedValueOnce({ status: 'COMPLETED', sessionId: SESSION_ID, answerId: ANSWER_ID, answer: completedAnswer(), citations: [] }) }
    const createRequestId = sequentialRequestIds()
    const conversation = makeConversation(api, makeStore(), { createRequestId })

    await conversation.submit('未签合同怎么办？')
    await conversation.retry()

    expect(api.askQuestion.mock.calls[1][0].clientRequestId)
      .toBe(api.askQuestion.mock.calls[0][0].clientRequestId)
    expect(createRequestId).toHaveBeenCalledTimes(1)
    expect(api.askQuestion).toHaveBeenLastCalledWith(expect.objectContaining({ sessionId: SESSION_ID }), TOKEN)
  })

  it('starts a new session without clearing unrelated browser state', async () => {
    const api = { askQuestion: vi.fn() }
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    sessionStorage.setItem('admin-token', 'keep')
    const conversation = makeConversation(api, {
      loadQaSession,
      saveQaSession,
      clearQaSession,
      startNewQaSession
    })
    conversation.state.question = '未签合同怎么办？'
    conversation.state.request = { clientRequestId: 'browser-request-id' }
    conversation.state.result = { status: 'COMPLETED' }

    conversation.newSession()

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem('admin-token')).toBe('keep')
    expect(conversation.state).toMatchObject({ phase: 'idle', question: '', request: null, result: null, error: null })
  })

  it('accumulates continuation params in memory only and preserves previous answers', async () => {
    const answer2 = '01K20000000000000000000000'
    const answer3 = '01K30000000000000000000000'
    const firstResult = {
      status: 'COMPLETED',
      sessionId: SESSION_ID,
      sessionToken: TOKEN,
      answerId: ANSWER_ID,
      answer: completedAnswer(),
      citations: [],
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: true,
        steps: [],
        items: [{ item_id: 'i2', status: 'MISSING_PARAMS', citation_nos: [] }],
        missing_params: [{
          item_id: 'i2', tool: 'calc_double_wage', key: 'monthly_wage',
          type: 'decimal', label: '月工资', required: true, format: 'money',
          constraints: { min: 0, scale: 2 }
        }]
      }
    }
    const secondResult = {
      status: 'COMPLETED',
      sessionId: SESSION_ID,
      answerId: answer2,
      answer: completedAnswer(),
      citations: [],
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: true,
        steps: [],
        items: [{ item_id: 'i2', status: 'MISSING_PARAMS', citation_nos: [] }],
        missing_params: [{
          item_id: 'i2', tool: 'calc_double_wage', key: 'unpaid_months',
          type: 'integer', label: '差额月数', required: true, format: 'months',
          constraints: { min: 1, max: 11 }
        }]
      }
    }
    const thirdResult = {
      status: 'COMPLETED',
      sessionId: SESSION_ID,
      answerId: answer3,
      answer: { conclusionSummary: '二倍工资差额已计算完成。' },
      citations: []
    }
    const api = {
      askQuestion: vi.fn()
        .mockResolvedValueOnce(firstResult)
        .mockResolvedValueOnce(secondResult)
        .mockResolvedValueOnce(thirdResult)
    }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    await conversation.submit('未签劳动合同能要多少二倍工资？')
    await conversation.submitContinuation({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { monthly_wage: '8500.50' }
    })
    await conversation.submitContinuation({
      parentAnswerId: answer2,
      itemId: 'i2',
      params: { unpaid_months: '3' }
    })

    expect(api.askQuestion.mock.calls.map(call => call[0].clientRequestId)).toEqual([
      'browser-request-1',
      'browser-request-2',
      'browser-request-3'
    ])
    expect(api.askQuestion.mock.calls[1][0].continuation).toEqual({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { monthly_wage: '8500.50' }
    })
    expect(api.askQuestion.mock.calls[2][0].continuation).toEqual({
      parentAnswerId: answer2,
      itemId: 'i2',
      params: { monthly_wage: '8500.50', unpaid_months: '3' }
    })
    expect(api.askQuestion.mock.calls[1][0].question).not.toContain('8500.50')
    expect(api.askQuestion.mock.calls[2][0].question).not.toContain('8500.50')
    expect(api.askQuestion.mock.calls[2][0].question).not.toContain('3')
    expect(conversation.state.previousResults.map(entry => entry.result.answerId)).toEqual([ANSWER_ID, answer2])
    expect(conversation.state.result.answerId).toBe(answer3)
    expect(conversation.state.confirmedCounts).toEqual({ i2: 2 })
    expect(JSON.stringify(sessionStorage)).not.toContain('8500.50')
    expect(JSON.stringify(localStorage)).not.toContain('8500.50')

    // Switching sessions clears in-memory confirmed parameters.
    conversation.newSession()
    expect(conversation.state.confirmedCounts).toEqual({})
    expect(conversation.state.previousResults).toEqual([])
    const fourthApi = {
      askQuestion: vi.fn().mockResolvedValue({
        status: 'COMPLETED', sessionId: '01KNEW00000000000000000000',
        answerId: ANSWER_ID, answer: completedAnswer(), citations: []
      })
    }
    api.askQuestion.mockImplementationOnce(fourthApi.askQuestion)
    await conversation.submitContinuation({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { unpaid_months: '2' }
    })
    expect(api.askQuestion.mock.calls[3][0].continuation.params).toEqual({ unpaid_months: '2' })
  })

  it('preserves continuation payload when retrying a failed continuation', async () => {
    const api = {
      askQuestion: vi.fn()
        .mockResolvedValueOnce({
          status: 'COMPLETED', sessionId: SESSION_ID, sessionToken: TOKEN,
          answerId: ANSWER_ID, answer: completedAnswer(), citations: []
        })
        .mockRejectedValueOnce({
          response: {
            status: 503,
            data: {
              data: {
                status: 'FAILED',
                diagnosticCode: 'CHAT_TIMEOUT',
                sessionId: SESSION_ID,
                answerId: '01K20000000000000000000000'
              }
            }
          }
        })
        .mockResolvedValueOnce({
          status: 'COMPLETED', sessionId: SESSION_ID,
          answerId: '01K30000000000000000000000', answer: completedAnswer(), citations: []
        })
    }
    const conversation = makeConversation(api, makeStore())

    await conversation.submit('二倍工资怎么算？')
    await conversation.submitContinuation({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { unpaid_months: '3' }
    })
    await conversation.retry()

    expect(api.askQuestion.mock.calls[2][0].clientRequestId)
      .not.toBe(api.askQuestion.mock.calls[1][0].clientRequestId)
    expect(api.askQuestion.mock.calls[2][0].continuation).toEqual({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { unpaid_months: '3' }
    })
    expect(conversation.state.previousResults).toHaveLength(1)
    expect(conversation.state.phase).toBe('completed')
  })

  it('clears confirmed params on 401/403 session expiration', async () => {
    const api = {
      askQuestion: vi.fn()
        .mockResolvedValueOnce({
          status: 'COMPLETED', sessionId: SESSION_ID, sessionToken: TOKEN,
          answerId: ANSWER_ID, answer: completedAnswer(), citations: []
        })
        .mockRejectedValueOnce({ response: { status: 403 } })
    }
    const store = makeStore()
    const conversation = makeConversation(api, store)

    await conversation.submit('二倍工资怎么算？')
    await conversation.submitContinuation({
      parentAnswerId: ANSWER_ID,
      itemId: 'i2',
      params: { monthly_wage: '7000' }
    })

    expect(store.clearQaSession).toHaveBeenCalledTimes(1)
    expect(conversation.state.confirmedCounts).toEqual({})
  })
})
