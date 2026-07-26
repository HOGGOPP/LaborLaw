import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearQaSession, loadQaSession, saveQaSession } from './sessionStore'
import { useQaConversation } from './useQaConversation'

const SESSION_ID = '01K00000000000000000000000'
const ANSWER_ID = '01K10000000000000000000000'
const TOKEN = 'session-secret'

function completedAnswer() {
  return { conclusionSummary: '可以主张权利。' }
}

function makeStore(session = null) {
  let current = session
  return {
    loadQaSession: vi.fn(() => current),
    saveQaSession: vi.fn(value => { current = value }),
    clearQaSession: vi.fn(() => { current = null })
  }
}

function makeConversation(api, sessionStore = makeStore(), options = {}) {
  return useQaConversation({
    api,
    sessionStore,
    pollIntervalMs: 10,
    pollTimeoutMs: 30,
    createRequestId: () => 'browser-request-id',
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
      clientRequestId: 'browser-request-id', question: '未签劳动合同怎么办？'
    }), undefined)
    expect(api.askQuestion.mock.calls[0][0]).not.toHaveProperty('sessionId')
    expect(store.saveQaSession).toHaveBeenCalledWith({ sessionId: SESSION_ID, sessionToken: TOKEN })
    expect(conversation.state.phase).toBe('completed')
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

  it('reuses the failed request id for manual retry', async () => {
    const api = { askQuestion: vi.fn()
      .mockResolvedValueOnce({ status: 'FAILED', sessionId: SESSION_ID, sessionToken: TOKEN, answerId: ANSWER_ID })
      .mockResolvedValueOnce({ status: 'COMPLETED', sessionId: SESSION_ID, answerId: ANSWER_ID, answer: completedAnswer(), citations: [] }) }
    const conversation = makeConversation(api)

    await conversation.submit('未签合同怎么办？')
    await conversation.retry()

    expect(api.askQuestion.mock.calls[1][0].clientRequestId)
      .toBe(api.askQuestion.mock.calls[0][0].clientRequestId)
    expect(api.askQuestion).toHaveBeenLastCalledWith(expect.objectContaining({ sessionId: SESSION_ID }), TOKEN)
  })

  it('starts a new session without clearing unrelated browser state', async () => {
    const api = { askQuestion: vi.fn() }
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    sessionStorage.setItem('admin-token', 'keep')
    const conversation = makeConversation(api, { loadQaSession, saveQaSession, clearQaSession })
    conversation.state.question = '未签合同怎么办？'
    conversation.state.request = { clientRequestId: 'browser-request-id' }
    conversation.state.result = { status: 'COMPLETED' }

    conversation.newSession()

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem('admin-token')).toBe('keep')
    expect(conversation.state).toMatchObject({ phase: 'idle', question: '', request: null, result: null, error: null })
  })
})
