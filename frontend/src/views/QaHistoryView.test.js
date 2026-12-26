import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import QaHistoryView from './QaHistoryView.vue'
import http from '../api/http'
import * as qaHistory from '../api/qaHistory'
import { archiveQaSession, loadQaSession, saveQaSession, startNewQaSession } from '../qa/sessionStore'

const SESSION_ID = '01K00000000000000000000000'
enableAutoUnmount(afterEach)

const TOKEN = 'session-secret'

const historyRow = {
  answerId: '01K10000000000000000000000',
  sequenceNo: 2,
  question: '入职两个月没签劳动合同怎么办？',
  status: 'COMPLETED',
  answer: {
    conclusionSummary: '可以评估二倍工资差额请求。',
    actionSteps: ['整理证据后申请仲裁'],
    evidenceChecklist: ['工资流水', '考勤记录'],
    cautions: ['注意仲裁时效'],
    disclaimer: '本回答仅供参考，不构成正式法律意见。'
  },
  citations: [{
    citationNo: 1,
    sourceTitle: '中华人民共和国劳动合同法',
    articleNo: '第八十二条',
    quote: '应当向劳动者每月支付二倍的工资。'
  }],
  createdAt: '2026-07-21T10:00:00',
  completedAt: '2026-07-21T10:30:00'
}

function mountView() {
  return mount(QaHistoryView, {
    global: { plugins: [ElementPlus] }
  })
}

function deferred() {
  let resolve
  let reject
  const promise = new Promise((onResolve, onReject) => {
    resolve = onResolve
    reject = onReject
  })
  return { promise, resolve, reject }
}

describe('getQaSessionHistory', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('uses the session endpoint and token header', async () => {
    vi.spyOn(http, 'get').mockResolvedValue({ records: [] })

    await qaHistory.getQaSessionHistory(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })

    expect(http.get).toHaveBeenCalledWith(
      `/api/qa/sessions/${encodeURIComponent(SESSION_ID)}/answers`,
      {
        params: { pageNo: 1, pageSize: 10 },
        headers: { 'X-QA-Session-Token': TOKEN }
      }
    )
  })

  it('does not contain old global record or citation routes', () => {
    const source = readFileSync(join(process.cwd(), 'src/api/qaHistory.js'), 'utf8')

    expect(source).not.toContain('/api/qa/records')
    expect(source).not.toContain('/api/qa/citations')
  })
})

describe('QaHistoryView', () => {
  beforeEach(() => {
    sessionStorage.clear()
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('shows guidance and makes no request when this tab has no QA session', async () => {
    const request = vi.spyOn(qaHistory, 'getQaSessionHistory')
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.get('[data-testid="qa-history-empty"]').text())
      .toContain('当前标签页还没有可读取的历史会话')
    expect(wrapper.text()).toContain('先到智能咨询提出一个具体问题')
    expect(request).not.toHaveBeenCalled()
  })

  it('loads an archived session after the user starts a new conversation', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    startNewQaSession()
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [historyRow], total: 1, current: 1, size: 10, pages: 1
    })

    const wrapper = mountView()
    await flushPromises()

    expect(loadQaSession()).toBeNull()
    expect(qaHistory.getQaSessionHistory).toHaveBeenCalledWith(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })
    expect(wrapper.text()).toContain(historyRow.question)
  })

  it('switches between archived session histories', async () => {
    const olderSession = { sessionId: SESSION_ID, sessionToken: TOKEN }
    const newerSession = { sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' }
    const newerRow = { ...historyRow, answerId: 'answer-new', question: 'newer session question' }
    saveQaSession(olderSession)
    startNewQaSession()
    saveQaSession(newerSession)
    startNewQaSession()
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockImplementation(sessionId => Promise.resolve({
      records: [sessionId === newerSession.sessionId ? newerRow : historyRow],
      total: 1, current: 1, size: 10, pages: 1
    }))

    const wrapper = mountView()
    await flushPromises()

    const sessionButtons = wrapper.findAll('[data-testid="qa-history-session"]')
    expect(sessionButtons).toHaveLength(2)
    expect(wrapper.text()).toContain(newerRow.question)
    await sessionButtons[1].trigger('click')
    await flushPromises()

    expect(qaHistory.getQaSessionHistory).toHaveBeenLastCalledWith(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })
    expect(wrapper.text()).toContain(historyRow.question)
    expect(wrapper.text()).not.toContain(newerRow.question)
  })

  it('discovers a stale request archived while the history view is open', async () => {
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [historyRow], total: 1, current: 1, size: 10, pages: 1
    })
    const wrapper = mountView()
    await flushPromises()

    archiveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    await flushPromises()

    expect(qaHistory.getQaSessionHistory).toHaveBeenCalledWith(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })
    expect(wrapper.text()).toContain(historyRow.question)
  })

  it('loads and renders only the current session history', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [historyRow],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })

    const wrapper = mountView()
    await flushPromises()

    expect(qaHistory.getQaSessionHistory).toHaveBeenCalledWith(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })
    expect(wrapper.text()).toContain('入职两个月没签劳动合同怎么办？')
    expect(wrapper.text()).toContain('已完成')
    expect(wrapper.get('details').element.open).toBe(false)
    expect(wrapper.get('details').text()).not.toMatch(/文档版本|片段 ID|降级/)
    expect(wrapper.text()).toContain('可以评估二倍工资差额请求。')
    expect(wrapper.text()).toContain('整理证据后申请仲裁')
    expect(wrapper.text()).toContain('工资流水')
    expect(wrapper.text()).toContain('注意仲裁时效')
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('第八十二条')
    expect(wrapper.text()).toContain('2026')
    expect(wrapper.text()).not.toContain(TOKEN)
    expect(wrapper.html()).not.toContain(TOKEN)
    expect(wrapper.text()).not.toContain('问题分类ID')
    expect(wrapper.text()).not.toContain('关键结论ID')
  })

  it('discovers a session created after the history view mounted', async () => {
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [historyRow],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })
    const wrapper = mountView()
    await flushPromises()
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })

    const discover = wrapper.find('[data-testid="qa-history-discover"]')
    expect(discover.exists()).toBe(true)
    await discover.trigger('click')
    await flushPromises()

    expect(qaHistory.getQaSessionHistory).toHaveBeenCalledWith(SESSION_ID, TOKEN, {
      pageNo: 1,
      pageSize: 10
    })
    expect(wrapper.text()).toContain(historyRow.question)
  })

  it('keeps newer rows when an older request resolves last', async () => {
    const older = deferred()
    const newer = deferred()
    const sessionB = { sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' }
    const newerRow = { ...historyRow, answerId: 'answer-new', question: '新会话问题' }
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockReturnValueOnce(older.promise)
      .mockReturnValueOnce(newer.promise)
    const wrapper = mountView()
    await Promise.resolve()

    saveQaSession(sessionB)
    expect(qaHistory.getQaSessionHistory).toHaveBeenCalledTimes(2)
    expect(qaHistory.getQaSessionHistory).toHaveBeenLastCalledWith(
      sessionB.sessionId, sessionB.sessionToken, { pageNo: 1, pageSize: 10 }
    )
    newer.resolve({ records: [newerRow], total: 1, current: 1, size: 10, pages: 1 })
    await flushPromises()
    older.resolve({ records: [historyRow], total: 1, current: 1, size: 10, pages: 1 })
    await flushPromises()

    expect(wrapper.text()).toContain('新会话问题')
    expect(wrapper.text()).not.toContain(historyRow.question)
  })

  it('does not clear a newer stored session after a stale auth rejection', async () => {
    const pending = deferred()
    const sessionB = { sessionId: '01KNEW00000000000000000000', sessionToken: 'new-secret' }
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockReturnValueOnce(pending.promise)
      .mockResolvedValueOnce({ records: [], total: 0, current: 1, size: 10, pages: 0 })
    const wrapper = mountView()
    await Promise.resolve()

    saveQaSession(sessionB)
    pending.reject({ response: { status: 401 } })
    await flushPromises()

    expect(loadQaSession()).toEqual(sessionB)
    expect(wrapper.find('[data-testid="qa-history-expired"]').exists()).toBe(false)
  })

  it('ignores an auth rejection after the history view unmounts', async () => {
    const pending = deferred()
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockReturnValueOnce(pending.promise)
      .mockResolvedValueOnce({ records: [], total: 0, current: 1, size: 10, pages: 0 })
    const wrapper = mountView()
    await Promise.resolve()

    wrapper.unmount()
    pending.reject({ response: { status: 401 } })
    await flushPromises()

    expect(loadQaSession()).toEqual({ sessionId: SESSION_ID, sessionToken: TOKEN })
  })

  it('uses compact pagination controls that remain usable at 320px', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [historyRow],
      total: 60,
      current: 1,
      size: 10,
      pages: 6
    })
    const wrapper = mountView()
    await flushPromises()

    const pagination = wrapper.getComponent({ name: 'ElPagination' })
    expect(pagination.props('pagerCount')).toBe(5)

    const styles = readFileSync(join(process.cwd(), 'src/styles.css'), 'utf8')
    expect(styles).toMatch(
      /@media \(max-width: 520px\)[\s\S]*\.qa-history-pagination[\s\S]*\.el-pagination__total[\s\S]*\.el-pagination__sizes/
    )
  })

  it('omits history citation links with unsafe URL schemes', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{
        ...historyRow,
        citations: [{
          ...historyRow.citations[0],
          sourceUrl: 'javascript:alert(document.domain)'
        }]
      }],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })

    const wrapper = mountView()
    await flushPromises()

    await wrapper.get('.citation-chip').trigger('click')
    expect(wrapper.get('[data-testid="qa-history-citation"] blockquote').text()).toBe(historyRow.citations[0].quote)
    expect(wrapper.find('[data-testid="qa-history-citation"] a').exists()).toBe(false)
  })

  it.each([401, 403])('clears only the QA session after a %i response', async status => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    sessionStorage.setItem('admin-token', 'keep')
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockRejectedValue({
      response: { status }
    })

    const wrapper = mountView()
    await flushPromises()

    expect(loadQaSession()).toBeNull()
    expect(sessionStorage.getItem('admin-token')).toBe('keep')
    expect(wrapper.get('[data-testid="qa-history-expired"]').text())
      .toContain('当前会话已失效，请重新发起咨询')
    expect(wrapper.findAll('[data-testid="qa-history-item"]')).toHaveLength(0)
  })

  it.each([401, 403])('removes an expired archived session after a %i without clearing another valid session', async status => {
    const expired = { sessionId: SESSION_ID, sessionToken: TOKEN }
    const valid = {
      sessionId: '01KNEW00000000000000000000',
      sessionToken: 'new-secret'
    }
    const validRow = {
      ...historyRow,
      answerId: 'answer-valid',
      question: 'valid session question'
    }
    saveQaSession(valid)
    archiveQaSession(expired)
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockImplementation(sessionId => {
      if (sessionId === expired.sessionId) {
        return Promise.reject({ response: { status } })
      }
      return Promise.resolve({
        records: [validRow], total: 1, current: 1, size: 10, pages: 1
      })
    })

    const wrapper = mountView()
    await flushPromises()
    await wrapper.findAll('[data-testid="qa-history-session"]')[0].trigger('click')
    await flushPromises()

    expect(loadQaSession()).toEqual(valid)
    expect(wrapper.text()).toContain(validRow.question)
    expect(wrapper.findAll('[data-testid="qa-history-session"]')).toHaveLength(1)
  })
  it('shows retry guidance when history loading fails', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockRejectedValue(new Error('network down'))

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.get('[data-testid="qa-history-failed"]').text())
      .toContain('历史记录加载失败')
    expect(loadQaSession()).toEqual({ sessionId: SESSION_ID, sessionToken: TOKEN })
  })
})
