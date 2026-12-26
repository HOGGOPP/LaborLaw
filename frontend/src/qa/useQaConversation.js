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
    error: null
  })
  let generation = 0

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
      } else {
        sessionStore.archiveQaSession(issuedSession)
      }
    }
  }

  async function send(request, requestGeneration) {
    const session = sessionStore.loadQaSession()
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
        }
        return failureResult
      }

      if ((errorStatus(error) === 401 || errorStatus(error) === 403)
        && isSameSession(session, sessionStore.loadQaSession())) {
        sessionStore.clearQaSession()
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
    const request = {
      clientRequestId: createRequestId(),
      question,
      jurisdictionCode,
      ...(asOfDate ? { asOfDate } : {})
    }
    return run(request, requestGeneration)
  }

  function retry() {
    if (!state.request) return Promise.resolve()
    const requestGeneration = ++generation
    const request = { ...state.request }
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
    state.phase = 'idle'
    state.question = ''
    state.request = null
    state.result = null
    state.error = null
  }

  return { state, submit, retry, newSession }
}
