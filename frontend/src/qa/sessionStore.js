const STORAGE_KEY = 'laborlaw.qa.session.v1'

export function loadQaSession() {
  const raw = sessionStorage.getItem(STORAGE_KEY)
  if (!raw) return null

  try {
    const value = JSON.parse(raw)
    if (!value?.sessionId || !value?.sessionToken) {
      clearQaSession()
      return null
    }
    return {
      sessionId: value.sessionId,
      sessionToken: value.sessionToken
    }
  } catch {
    clearQaSession()
    return null
  }
}

export function saveQaSession(value) {
  if (!value?.sessionId || !value?.sessionToken) {
    throw new TypeError('invalid QA session')
  }
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({
    sessionId: value.sessionId,
    sessionToken: value.sessionToken
  }))
}

export function clearQaSession() {
  sessionStorage.removeItem(STORAGE_KEY)
}
