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

  it('previews the first question and latest status of every session before switching', async () => {
    const firstQuestion = '2026年杭州市月最低工资标准是多少'
    const records = {
      one: [{ question: '工伤申请时限？', status: 'COMPLETED' }],
      two: [{ question: firstQuestion, status: 'INSUFFICIENT' }],
      three: [
        { answerId: 'latest', sequenceNo: 2, question: '后续问题', status: 'REFUSED' },
        { answerId: 'first', sequenceNo: 1, question: '  如何   准备材料？ ', status: 'COMPLETED' }
      ]
    }
    for (const sessionId of Object.keys(records)) {
      saveQaSession({ sessionId, sessionToken: TOKEN + sessionId })
    }
    const request = vi.spyOn(qaHistory, 'getQaSessionHistory').mockImplementation(async sessionId => ({
      records: records[sessionId]
    }))
    const wrapper = mountView()
    await flushPromises()

    const buttons = wrapper.findAll('nav[aria-label="历史会话"] button')
    expect(buttons.map(button => button.attributes('aria-pressed'))).toEqual(['true', 'false', 'false'])
    expect(buttons[0].text()).toContain('历史会话 3')
    expect(buttons[0].text()).toContain('如何 准备材料？')
    expect(buttons[0].text()).not.toContain('后续问题')
    expect(buttons[1].text()).toContain(firstQuestion.slice(0, 14) + '…')
    expect(buttons[1].text()).not.toContain(firstQuestion)
    expect(buttons[2].text()).toContain('工伤申请时限？')
    expect(buttons.map(button => button.get('.qa-badge').text()))
      .toEqual(['安全拒答', '依据不足 · 已拦截', '已完成'])
    expect(request).toHaveBeenCalledTimes(3)
    expect(request).toHaveBeenCalledWith('one', TOKEN + 'one', { pageNo: 1, pageSize: 1 })
    expect(wrapper.html()).not.toContain(TOKEN)
    expect(JSON.stringify(sessionStorage)).not.toContain('材料')
  })

  it('fetches just the oldest question for a multi-page preview and keeps its latest status', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    const request = vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockResolvedValueOnce({ records: [historyRow], current: 1, size: 10, total: 23, pages: 3 })
      .mockResolvedValueOnce({ records: [{ question: '首问内容', status: 'REFUSED' }] })
    const wrapper = mountView()
    await flushPromises()

    expect(request).toHaveBeenLastCalledWith(SESSION_ID, TOKEN, { pageNo: 23, pageSize: 1 })
    const button = wrapper.get('[data-testid="qa-history-session"]')
    expect(button.text()).toContain('首问内容')
    expect(button.text()).toContain('已完成')
    expect(wrapper.get('[data-testid="qa-history-item"]').text()).toContain(historyRow.question)
  })

  it('keeps the numbered switch usable when previews fail or contain only an answer ID', async () => {
    archiveQaSession({ sessionId: 'older', sessionToken: 'old-secret' })
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockResolvedValueOnce({ records: [{ answerId: 'answer-only' }] })
      .mockRejectedValueOnce({ response: { status: 403 } })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('[data-testid="qa-history-session"]').map(button => button.text()))
      .toEqual(['历史会话 2', '历史会话 1'])
    expect(wrapper.find('[data-testid="qa-history-expired"]').exists()).toBe(false)
    expect(loadQaSession()).toEqual({ sessionId: SESSION_ID, sessionToken: TOKEN })
  })

  it('keeps other previews available when the selected history fails to load', async () => {
    archiveQaSession({ sessionId: 'older', sessionToken: 'old-secret' })
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory')
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValueOnce({ records: [{ question: '另一个会话', status: 'COMPLETED' }] })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.find('[data-testid="qa-history-failed"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="qa-history-session"]')[1].text()).toContain('另一个会话')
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

  it('deduplicates history by title and article when chunk IDs are omitted', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    const first = { citationNo: 1, sourceTitle: '工伤保险条例', articleNo: '第十八条', relevanceScore: 0.03200204813108039 }
    const second = { citationNo: 2, sourceTitle: '工伤保险条例', articleNo: '第十七条', relevanceScore: 0.029726775956284153 }
    const other = { ...second, citationNo: 3, sourceTitle: '劳动合同法' }
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{ ...historyRow, citations: [second, first, { ...first, quote: '另一段' }, second, other] }]
    })
    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.findAll('.citation-chip b').map(label => label.text())).toEqual(['[1]', '[2]', '[3]'])
    expect(wrapper.get('details').text()).toContain('引用 3 条')
    expect(wrapper.findAll('details .trace-tags + .trace-tags code').map(tag => tag.text()))
      .toEqual(['引用 1', '相关度 0.0320', '引用 2', '相关度 0.0297', '引用 3', '相关度 0.0297'])
  })

  it('shows a closed trace for an insufficient answer even with only its public status', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{ answerId: 'u01', status: 'INSUFFICIENT' }]
    })
    const wrapper = mountView()
    await flushPromises()

    const trace = wrapper.get('[data-testid="qa-history-item"] details')
    expect(trace.element.open).toBe(false)
    expect(trace.get('code').text()).toBe('INSUFFICIENT')
    expect(trace.text()).not.toMatch(/引用|降级|相关度/)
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

  it('shows agent trace summary read-only in history without rendering param form', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{
        ...historyRow,
        agent_trace: {
          version: 1,
          route: 'FAST_PATH',
          partial: true,
          steps: [
            { type: 'RETRIEVE', item_id: 'i1', hit_count: 2, elapsed_ms: 9 }
          ],
          items: [
            { item_id: 'i1', status: 'ANSWERED', citation_nos: [1] },
            { item_id: 'i2', status: 'MISSING_PARAMS', citation_nos: [] }
          ],
          missing_params: [{
            item_id: 'i2',
            tool: 'calc_double_wage',
            key: 'unpaid_months',
            type: 'integer',
            label: '差额月数',
            required: true,
            format: 'months',
            constraints: { min: 1, max: 11 }
          }]
        }
      }],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })

    const wrapper = mountView()
    await flushPromises()

    expect(wrapper.get('[data-testid="qa-history-item"] .qa-badge').text()).toBe('部分已核验 / 待补充')
    expect(wrapper.get('[data-testid="qa-history-item"] details').element.open).toBe(false)
    const trace = wrapper.get('[data-testid="qa-agent-trace"]')
    expect(trace.text()).toContain('直达')
    expect(trace.text()).toContain('命中 2 条')
    expect(trace.text()).toContain('待补参 1 项（历史记录只读）')
    expect(wrapper.find('[data-testid="qa-param-form"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="qa-history-item"] form').exists()).toBe(false)
    expect(wrapper.find('[data-testid="qa-history-item"] input').exists()).toBe(false)
  })

  it('keeps INSUFFICIENT AGENT calc_severance missing_params strictly read-only in history', async () => {
    saveQaSession({ sessionId: SESSION_ID, sessionToken: TOKEN })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{
        answerId: 'WYFQPN8GHWXWJK2X68PJ1D8HZ6',
        sequenceNo: 1,
        question: '帮我算一下违法解除劳动合同赔偿金应该赔多少？',
        status: 'INSUFFICIENT',
        citations: [],
        agent_trace: {
          version: 1,
          route: 'AGENT',
          partial: false,
          steps: [{ type: 'TOOL', item_id: 'i1', tool: 'calc_severance', elapsed_ms: 1 }],
          items: [{ item_id: 'i1', status: 'MISSING_PARAMS', citation_nos: [] }],
          missing_params: [
            {
              item_id: 'i1', tool: 'calc_severance', key: 'monthly_wage',
              type: 'decimal', label: '月工资', required: true, format: 'money',
              constraints: { min: 0, scale: 2 }
            },
            {
              item_id: 'i1', tool: 'calc_severance', key: 'service_months',
              type: 'integer', label: '工作月数', required: true, format: 'months',
              constraints: { min: 0 }
            }
          ]
        }
      }],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })

    const wrapper = mountView()
    await flushPromises()

    const notice = wrapper.get('[data-testid="qa-insufficient"]')
    expect(notice.text()).toContain('需要补充计算参数（历史记录只读）')
    expect(notice.text()).toContain('待补充 2 项计算参数')
    expect(notice.text()).not.toContain('现有法律依据不足，已主动拦截')
    expect(wrapper.get('[data-testid="qa-agent-trace"]').text()).toContain('待补参 2 项（历史记录只读）')
    expect(wrapper.find('[data-testid="qa-param-form"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="qa-history-item"] form').exists()).toBe(false)
    expect(wrapper.find('[data-testid="qa-history-item"] input').exists()).toBe(false)
  })
})
