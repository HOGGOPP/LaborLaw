import { beforeEach, describe, expect, it } from 'vitest'
import {
  archiveQaSession,
  clearQaSession,
  listQaSessions,
  QA_SESSIONS_CHANGED_EVENT,
  loadQaSession,
  removeQaSession,
  saveQaSession,
  startNewQaSession
} from './sessionStore'

const SESSION_ID = '01K00000000000000000000000'
const TOKEN = 'secret-token'
const STORAGE_KEY = 'laborlaw.qa.session.v1'

describe('QA session storage', () => {
  beforeEach(() => {
    sessionStorage.clear()
  })

  it('returns null and removes malformed session values', () => {
    sessionStorage.setItem(STORAGE_KEY, '{bad json')

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull()
  })

  it('returns null and removes sessions missing required fields', () => {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ sessionId: SESSION_ID }))

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull()
  })

  it('clears only QA session keys', () => {
    sessionStorage.setItem('unrelated', 'keep')
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

    clearQaSession()

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem('unrelated')).toBe('keep')
  })

  it('rejects attempts to save incomplete credentials', () => {
    expect(() => saveQaSession({ sessionId: SESSION_ID })).toThrow('invalid QA session')
  })

  it('migrates a legacy active-only session before starting a new conversation', () => {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify({
      sessionId: SESSION_ID,
      sessionToken: TOKEN
    }))

    startNewQaSession()

    expect(loadQaSession()).toBeNull()
    expect(listQaSessions()).toEqual([
      { sessionId: SESSION_ID, sessionToken: TOKEN }
    ])
  })
  it('keeps completed sessions available after starting a new conversation', () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

    startNewQaSession()

    expect(loadQaSession()).toBeNull()
    expect(listQaSessions()).toEqual([
      { sessionId: SESSION_ID, sessionToken: TOKEN }
    ])
  })

  it('emits a credential-free session change event', () => {
    let receivedEvent
    window.addEventListener(QA_SESSIONS_CHANGED_EVENT, event => {
      receivedEvent = event
    }, { once: true })

    archiveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

    expect(receivedEvent).toBeInstanceOf(Event)
    expect(receivedEvent).not.toBeInstanceOf(CustomEvent)
    expect(JSON.stringify(receivedEvent)).not.toContain(TOKEN)
  })
  it('archives a stale response without making it the active conversation', () => {
    archiveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

    expect(loadQaSession()).toBeNull()
    expect(listQaSessions()).toEqual([
      { sessionId: SESSION_ID, sessionToken: TOKEN }
    ])
  })
  it('removes only the selected archived session', () => {
    const active = {
      sessionId: '01KNEW00000000000000000000',
      sessionToken: 'new-secret'
    }
    archiveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    saveQaSession(active)

    removeQaSession(SESSION_ID)

    expect(loadQaSession()).toEqual(active)
    expect(listQaSessions()).toEqual([active])
  })
})
