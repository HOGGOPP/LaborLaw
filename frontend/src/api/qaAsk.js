import http from './http'

const QA_REQUEST_TIMEOUT_MS = 210000

export function askQuestion(payload, sessionToken) {
  const headers = payload.sessionId && sessionToken
    ? { 'X-QA-Session-Token': sessionToken }
    : undefined
  const body = {
    clientRequestId: payload.clientRequestId,
    question: payload.question,
    jurisdictionCode: payload.jurisdictionCode || 'CN',
    ...(payload.asOfDate ? { asOfDate: payload.asOfDate } : {}),
    ...(payload.sessionId ? { sessionId: payload.sessionId } : {})
  }

  return http.post('/api/qa/ask', body, {
    ...(headers ? { headers } : {}),
    timeout: QA_REQUEST_TIMEOUT_MS
  })
}
