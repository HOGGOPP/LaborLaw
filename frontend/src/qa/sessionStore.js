const ACTIVE_STORAGE_KEY = 'laborlaw.qa.session.v1'
const ARCHIVE_STORAGE_KEY = 'laborlaw.qa.sessions.v2'
export const QA_SESSIONS_CHANGED_EVENT = 'laborlaw:qa-sessions-changed'

function normalizeSession(value) {
  if (!value?.sessionId || !value?.sessionToken) return null
  return {
    sessionId: value.sessionId,
    sessionToken: value.sessionToken
  }
}

function notifySessionsChanged() {
  window.dispatchEvent(new Event(QA_SESSIONS_CHANGED_EVENT))
}

function readArchive() {
  const raw = sessionStorage.getItem(ARCHIVE_STORAGE_KEY)
  if (!raw) return []

  try {
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) throw new TypeError('invalid QA session archive')

    const seen = new Set()
    return parsed.flatMap(value => {
      const session = normalizeSession(value)
      if (!session || seen.has(session.sessionId)) return []
      seen.add(session.sessionId)
      return [session]
    })
  } catch {
    sessionStorage.removeItem(ARCHIVE_STORAGE_KEY)
    return []
  }
}

function writeArchive(sessions) {
  sessionStorage.setItem(ARCHIVE_STORAGE_KEY, JSON.stringify(sessions))
}

function upsertArchive(session) {
  writeArchive([
    session,
    ...readArchive().filter(item => item.sessionId !== session.sessionId)
  ])
}

function readActiveSession() {
  const raw = sessionStorage.getItem(ACTIVE_STORAGE_KEY)
  if (!raw) return null
  try {
    return normalizeSession(JSON.parse(raw))
  } catch {
    return null
  }
}

export function loadQaSession() {
  const session = readActiveSession()
  if (!session) {
    sessionStorage.removeItem(ACTIVE_STORAGE_KEY)
    return null
  }
  return session
}

export function listQaSessions() {
  const active = loadQaSession()
  const archived = readArchive()
  if (!active || archived.some(item => item.sessionId === active.sessionId)) {
    return archived
  }

  const migrated = [active, ...archived]
  writeArchive(migrated)
  return migrated
}

export function archiveQaSession(value) {
  const session = normalizeSession(value)
  if (!session) throw new TypeError('invalid QA session')

  upsertArchive(session)
  notifySessionsChanged()
}

export function saveQaSession(value) {
  const session = normalizeSession(value)
  if (!session) throw new TypeError('invalid QA session')

  sessionStorage.setItem(ACTIVE_STORAGE_KEY, JSON.stringify(session))
  archiveQaSession(session)
}

export function startNewQaSession() {
  const active = readActiveSession()
  if (active) upsertArchive(active)
  sessionStorage.removeItem(ACTIVE_STORAGE_KEY)
  notifySessionsChanged()
}

export function removeQaSession(sessionId) {
  const active = readActiveSession()
  if (active?.sessionId === sessionId) {
    sessionStorage.removeItem(ACTIVE_STORAGE_KEY)
  }
  writeArchive(readArchive().filter(item => item.sessionId !== sessionId))
  notifySessionsChanged()
}

export function clearQaSession() {
  const active = readActiveSession()
  sessionStorage.removeItem(ACTIVE_STORAGE_KEY)
  if (active) {
    writeArchive(readArchive().filter(item => item.sessionId !== active.sessionId))
  }
  notifySessionsChanged()
}
