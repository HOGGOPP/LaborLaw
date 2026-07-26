import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import QaHistoryView from './QaHistoryView.vue'
import http from '../api/http'
import * as qaHistory from '../api/qaHistory'
import { loadQaSession, saveQaSession } from '../qa/sessionStore'

const SESSION_ID = '01K00000000000000000000000'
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
      .toContain('当前标签页还没有问答会话')
    expect(wrapper.text()).toContain('先到智能咨询提出一个具体问题')
    expect(request).not.toHaveBeenCalled()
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
    expect(wrapper.text()).toContain('可以评估二倍工资差额请求。')
    expect(wrapper.text()).toContain('整理证据后申请仲裁')
    expect(wrapper.text()).toContain('工资流水')
    expect(wrapper.text()).toContain('注意仲裁时效')
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('第八十二条')
    expect(wrapper.text()).toContain('2026')
    expect(wrapper.text()).not.toContain(TOKEN)
    expect(wrapper.text()).not.toContain('问题分类ID')
    expect(wrapper.text()).not.toContain('关键结论ID')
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
