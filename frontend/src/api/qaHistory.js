import http from './http'

export function getQaSessionHistory(sessionId, token, params = {}) {
  return http.get(`/api/qa/sessions/${encodeURIComponent(sessionId)}/answers`, {
    params,
    headers: { 'X-QA-Session-Token': token }
  })
}

export function normalizeQaHistoryPage(payload) {
  const data = payload || {}
  const records = Array.isArray(data.records)
    ? data.records
    : Array.isArray(data.list)
      ? data.list
      : []
  const total = Number(data.total ?? records.length ?? 0)
  const current = Number(data.current ?? data.pageNo ?? 1)
  const size = Number(data.size ?? data.pageSize ?? 10)
  const pages = Number(data.pages ?? Math.max(1, Math.ceil(total / Math.max(size, 1))))

  return { records, total, current, size, pages }
}
