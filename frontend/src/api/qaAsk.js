import http from './http'

const QA_REQUEST_TIMEOUT_MS = 240000

export function askQuestion(payload, sessionToken) {
  const headers = payload.sessionId && sessionToken
    ? { 'X-QA-Session-Token': sessionToken }
    : undefined
  const body = {
    clientRequestId: payload.clientRequestId,
    question: payload.question,
    jurisdictionCode: payload.jurisdictionCode || 'CN',
    supportsAgentTrace: true,
    ...(payload.asOfDate ? { asOfDate: payload.asOfDate } : {}),
    ...(payload.sessionId ? { sessionId: payload.sessionId } : {}),
    ...(payload.continuation
      ? {
          continuation: {
            ...payload.continuation,
            ...(payload.continuation.params && typeof payload.continuation.params === 'object'
              ? { params: { ...payload.continuation.params } }
              : {})
          }
        }
      : {})
  }

  return http.post('/api/qa/ask', body, {
    ...(headers ? { headers } : {}),
    timeout: QA_REQUEST_TIMEOUT_MS
  })
}
