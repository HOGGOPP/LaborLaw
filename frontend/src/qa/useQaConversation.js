import { reactive } from 'vue'
import * as qaApi from '../api/qaAsk'
import * as browserSessionStore from './sessionStore'

const TERMINAL_PHASES = {
  COMPLETED: 'completed',
  INSUFFICIENT: 'insufficient',
  REFUSED: 'refused',
  FAILED: 'failed'
}

function wait(milliseconds) {
  return new Promise(resolve => setTimeout(resolve, milliseconds))
}

function errorStatus(error) {
  return error?.response?.status ?? error?.responseStatus
}

function safeQaFailureResult(error) {
  const payload = error?.response?.data?.data ?? error?.responseBody?.data
  return payload && typeof payload === 'object' && typeof payload.status === 'string'
    ? payload
    : null
}

function isSameSession(first, second) {
  return Boolean(first?.sessionId && first?.sessionToken
    && first.sessionId === second?.sessionId
    && first.sessionToken === second?.sessionToken)
}
function toError(error) {
  return error instanceof Error ? error : new Error(error?.message || 'QA request failed')
}

const SAFE_PARENT_ANSWER_ID = /^[0-9A-HJKMNP-TV-Z]{26}$/
const SAFE_ITEM_ID = /^(?:i|q|item[-_]?)[1-9][0-9]{0,2}$/

export function useQaConversation({
  api = qaApi,
  sessionStore = browserSessionStore,
  pollIntervalMs = 1000,
  pollTimeoutMs = 30000,
  createRequestId = () => crypto.randomUUID()
} = {}) {
  const state = reactive({
    phase: 'idle',
    question: '',
    request: null,
    result: null,
    error: null,
    previousResults: [],
    confirmedCounts: {}
  })
  let generation = 0
  // 补参值仅保存在当前页面内存，不写入任何浏览器存储。
  let confirmedParamsByItem = new Map()
  let confirmedSessionId = null

  function clearConfirmedParams() {
    confirmedParamsByItem = new Map()
    confirmedSessionId = null
    state.confirmedCounts = {}
  }

  function syncConfirmedSession(sessionId) {
    if (confirmedSessionId && confirmedSessionId !== sessionId) {
      clearConfirmedParams()
    }
    if (sessionId) confirmedSessionId = sessionId
  }

  function updateConfirmedCounts() {
    const counts = {}
    for (const [itemId, params] of confirmedParamsByItem.entries()) {
      counts[itemId] = Object.keys(params).length
    }
    state.confirmedCounts = counts
  }

  function isCurrent(requestGeneration) {
    return generation === requestGeneration
  }

  function fail(error, requestGeneration) {
    if (!isCurrent(requestGeneration)) return
    state.phase = 'failed'
    state.error = toError(error)
  }

  function saveIssuedSession(response, activate = true) {
    if (response?.sessionId && response?.sessionToken) {
      const issuedSession = {
        sessionId: response.sessionId,
        sessionToken: response.sessionToken
      }
      if (activate) {
        sessionStore.saveQaSession(issuedSession)
        syncConfirmedSession(response.sessionId)
      } else {
        sessionStore.archiveQaSession(issuedSession)
      }
    }
  }

  async function send(request, requestGeneration) {
    const session = sessionStore.loadQaSession()
    syncConfirmedSession(session?.sessionId || null)
    const payload = {
      ...request,
      ...(session ? { sessionId: session.sessionId } : {})
    }

    try {
      const response = await api.askQuestion(payload, session?.sessionToken)
      if (!isCurrent(requestGeneration)) {
        saveIssuedSession(response, false)
        return null
      }

      saveIssuedSession(response)
      if (response?.sessionId) {
        request.sessionId = response.sessionId
        syncConfirmedSession(response.sessionId)
      }
      return response
    } catch (error) {
      const failureResult = safeQaFailureResult(error)
      if (!isCurrent(requestGeneration)) {
        saveIssuedSession(failureResult, false)
        return null
      }

      if (failureResult) {
        saveIssuedSession(failureResult)
        if (failureResult.sessionId) {
          request.sessionId = failureResult.sessionId
          syncConfirmedSession(failureResult.sessionId)
        }
        return failureResult
      }

      if ((errorStatus(error) === 401 || errorStatus(error) === 403)
        && isSameSession(session, sessionStore.loadQaSession())) {
        sessionStore.clearQaSession()
        clearConfirmedParams()
      }
      fail(error, requestGeneration)
      return null
    }
  }

  function applyResponse(response, requestGeneration) {
    if (!response || !isCurrent(requestGeneration)) return false
    if (response.status === 'GENERATING') {
      state.phase = 'generating'
      return true
    }

    state.result = response
    state.phase = TERMINAL_PHASES[response.status] || 'failed'
    state.error = state.phase === 'failed'
      ? new Error(response.diagnosticCode || 'QA request failed')
      : null
    return false
  }

  async function poll(request, requestGeneration) {
    const deadline = Date.now() + pollTimeoutMs
    while (isCurrent(requestGeneration) && Date.now() < deadline) {
      await wait(Math.min(pollIntervalMs, deadline - Date.now()))
      if (!isCurrent(requestGeneration) || Date.now() >= deadline) break

      const response = await send(request, requestGeneration)
      if (!applyResponse(response, requestGeneration)) return
    }

    if (isCurrent(requestGeneration)) {
      fail(new Error('QA generation timed out'), requestGeneration)
    }
  }

  async function run(request, requestGeneration) {
    state.phase = 'submitting'
    state.question = request.question
    state.request = request
    state.result = null
    state.error = null

    const response = await send(request, requestGeneration)
    if (applyResponse(response, requestGeneration)) {
      await poll(request, requestGeneration)
    }
  }

  function submit(question, { jurisdictionCode = 'CN', asOfDate } = {}) {
    const requestGeneration = ++generation
    state.previousResults = []
    const request = {
      clientRequestId: createRequestId(),
      question,
      jurisdictionCode,
      ...(asOfDate ? { asOfDate } : {})
    }
    return run(request, requestGeneration)
  }

  function submitContinuation({
    parentAnswerId,
    itemId,
    params,
    question = '请按补充的信息重新计算。',
    jurisdictionCode = 'CN',
    asOfDate
  } = {}) {
    if (typeof parentAnswerId !== 'string' || !SAFE_PARENT_ANSWER_ID.test(parentAnswerId)) {
      return Promise.resolve()
    }
    if (typeof itemId !== 'string' || !SAFE_ITEM_ID.test(itemId)) {
      return Promise.resolve()
    }
    if (!params || typeof params !== 'object') {
      return Promise.resolve()
    }

    const session = sessionStore.loadQaSession()
    syncConfirmedSession(session?.sessionId || null)

    const previous = confirmedParamsByItem.get(itemId) || {}
    const merged = { ...previous }
    let accepted = 0
    for (const [key, rawValue] of Object.entries(params)) {
      if (!key || typeof key !== 'string') continue
      const value = String(rawValue ?? '').trim()
      if (!value || value.length > 64) continue
      merged[key] = value
      accepted += 1
    }
    if (!accepted || !Object.keys(merged).length) {
      return Promise.resolve()
    }

    confirmedParamsByItem.set(itemId, merged)
    updateConfirmedCounts()

    if (state.result) {
      const last = state.previousResults[state.previousResults.length - 1]
      if (!last || last.result?.answerId !== state.result.answerId || !state.result.answerId) {
        state.previousResults = [
          ...state.previousResults,
          { question: state.question, result: state.result }
        ]
      }
    }

    const requestGeneration = ++generation
    const request = {
      clientRequestId: createRequestId(),
      question,
      jurisdictionCode,
      ...(asOfDate ? { asOfDate } : {}),
      continuation: {
        parentAnswerId,
        itemId,
        params: { ...merged }
      }
    }
    return run(request, requestGeneration)
  }

  function retry() {
    if (!state.request) return Promise.resolve()
    const requestGeneration = ++generation
    const request = {
      ...state.request,
      ...(state.request.continuation
        ? {
            continuation: {
              ...state.request.continuation,
              params: { ...state.request.continuation.params }
            }
          }
        : {})
    }
    // A confirmed terminal failure is persisted. Reusing its ID only replays that failure.
    // Keep the original ID when the previous request's outcome is unknown.
    if (state.result?.status === 'FAILED'
        && ['CHAT_UNAVAILABLE', 'CHAT_TIMEOUT', 'CHAT_RATE_LIMITED'].includes(state.result.diagnosticCode)) {
      request.clientRequestId = createRequestId()
    }
    return run(request, requestGeneration)
  }

  function newSession() {
    generation += 1
    sessionStore.startNewQaSession()
    clearConfirmedParams()
    state.phase = 'idle'
    state.question = ''
    state.request = null
    state.result = null
    state.error = null
    state.previousResults = []
  }

  return { state, submit, submitContinuation, retry, newSession }
}
