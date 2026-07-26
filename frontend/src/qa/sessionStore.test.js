import { beforeEach, describe, expect, it } from 'vitest'
import { clearQaSession, loadQaSession, saveQaSession } from './sessionStore'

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
})
