import { mount } from '@vue/test-utils'
import { reactive } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'

const harness = vi.hoisted(() => ({ conversation: null }))

vi.mock('../qa/useQaConversation', () => ({
  useQaConversation: () => harness.conversation
}))

import QaConsultView from './QaConsultView.vue'

function completedResult(overrides = {}) {
  return {
    status: 'COMPLETED',
    answer: {
      conclusionSummary: '可以结合入职时间主张未签书面劳动合同的二倍工资差额。',
      actionSteps: ['整理入职时间和工资记录', '向劳动仲裁委员会提交申请'],
      evidenceChecklist: ['工资流水', '考勤记录'],
      cautions: ['留意仲裁时效'],
      disclaimer: '本回答仅供参考，不构成正式法律意见。'
    },
    citations: [],
    ...overrides
  }
}

function mountView() {
  return mount(QaConsultView, {
    global: { plugins: [ElementPlus] }
  })
}

describe('QaConsultView', () => {
  beforeEach(() => {
    harness.conversation = {
      state: reactive({
        phase: 'idle',
        question: '',
        request: null,
        result: null,
        error: null
      }),
      submit: vi.fn().mockResolvedValue(),
      retry: vi.fn().mockResolvedValue(),
      newSession: vi.fn()
    }
  })

  it('submits a trimmed concrete question and disables invalid lengths', async () => {
    const wrapper = mountView()
    const textarea = wrapper.get('[data-testid="qa-question"]')
    const submit = wrapper.get('[data-testid="qa-submit"]')

    expect(submit.attributes('disabled')).toBeDefined()

    await textarea.setValue('  未签劳动合同怎么办？  ')
    expect(submit.attributes('disabled')).toBeUndefined()
    await submit.trigger('click')

    expect(harness.conversation.submit).toHaveBeenCalledWith('未签劳动合同怎么办？')

    await textarea.setValue('问')
    expect(submit.attributes('disabled')).toBeDefined()
    await textarea.setValue('问'.repeat(2001))
    expect(submit.attributes('disabled')).toBeDefined()
  })

  it.each([
    ['CHAT_UNAVAILABLE', '大模型服务暂不可用'],
    ['CHAT_RATE_LIMITED', '大模型请求已限流'],
    ['CHAT_TIMEOUT', '大模型响应超时']
  ])('uses a safe message for %s', (diagnosticCode, expected) => {
    harness.conversation.state.phase = 'failed'
    harness.conversation.state.result = {
      status: 'FAILED', diagnosticCode, answer: { conclusionSummary: 'private provider' }
    }
    const wrapper = mountView()
    expect(wrapper.get('[data-testid="qa-failed"]').text()).toContain(expected)
    expect(wrapper.text()).not.toContain('private provider')
    expect(wrapper.find('[data-testid="qa-insufficient"]').exists()).toBe(false)
  })

  it('gives the question textarea a durable accessible name', () => {
    const wrapper = mountView()

    expect(wrapper.get('[data-testid="qa-question"]').attributes('aria-label'))
      .toBe('请描述你的劳动问题')
  })

  it('shows an explicit generating state and prevents duplicate submission', () => {
    harness.conversation.state.phase = 'generating'
    const wrapper = mountView()

    expect(wrapper.get('[data-testid="qa-generating"]').text()).toContain('正在生成')
    expect(wrapper.get('[data-testid="qa-submit"]').attributes('disabled')).toBeDefined()
  })

  it('renders the completed structured answer and backend disclaimer verbatim', () => {
    harness.conversation.state.result = completedResult()
    harness.conversation.state.phase = 'completed'
    const wrapper = mountView()

    const answer = wrapper.get('[data-testid="qa-answer"]')
    expect(answer.text()).toContain('可以结合入职时间主张未签书面劳动合同的二倍工资差额。')
    expect(answer.text()).toContain('整理入职时间和工资记录')
    expect(answer.text()).toContain('工资流水')
    expect(answer.text()).toContain('留意仲裁时效')
    expect(answer.text()).toContain('本回答仅供参考，不构成正式法律意见。')
  })

  it('renders only citations returned by the backend', () => {
    harness.conversation.state.result = completedResult({
      citations: [{
        citationNo: 1,
        sourceTitle: '中华人民共和国劳动合同法',
        articleNo: '第八十二条',
        quote: '应当向劳动者每月支付二倍的工资。'
      }]
    })
    harness.conversation.state.phase = 'completed'
    const wrapper = mountView()

    expect(wrapper.findAll('[data-testid="qa-citation"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('第八十二条')
    expect(wrapper.text()).toContain('应当向劳动者每月支付二倍的工资。')
    expect(wrapper.text()).not.toContain('人社部门劳动保障监察指引')
  })

  it('omits citation links with unsafe URL schemes', () => {
    harness.conversation.state.result = completedResult({
      citations: [{
        citationNo: 1,
        sourceTitle: '测试来源',
        quote: '测试引用。',
        sourceUrl: 'javascript:alert(document.domain)'
      }]
    })
    harness.conversation.state.phase = 'completed'
    const wrapper = mountView()

    expect(wrapper.find('[data-testid="qa-citation"] a').exists()).toBe(false)
  })

  it.each([
    ['insufficient', '现有法律依据不足'],
    ['refused', '超出劳动合同法律咨询范围'],
    ['failed', '回答生成失败']
  ])('shows actionable %s guidance', (phase, guidance) => {
    harness.conversation.state.phase = phase
    harness.conversation.state.result = completedResult({ status: phase.toUpperCase() })
    const wrapper = mountView()

    expect(wrapper.get(`[data-testid="qa-${phase}"]`).text()).toContain(guidance)
  })

  it('restarts an expired authenticated request as a fresh session', async () => {
    harness.conversation.state.phase = 'failed'
    harness.conversation.state.error = { response: { status: 401 } }
    const wrapper = mountView()
    await wrapper.get('[data-testid="qa-question"]').setValue('继续查询这个问题')

    await wrapper.get('[data-testid="qa-retry"]').trigger('click')

    expect(harness.conversation.newSession).toHaveBeenCalledTimes(1)
    expect(harness.conversation.submit).toHaveBeenCalledWith('继续查询这个问题')
    expect(harness.conversation.retry).not.toHaveBeenCalled()
  })

  it('starts a new QA session without retaining the typed question', async () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult()
    const wrapper = mountView()
    await wrapper.get('[data-testid="qa-question"]').setValue('上一轮问题')

    await wrapper.get('[data-testid="qa-new-session"]').trigger('click')

    expect(harness.conversation.newSession).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[data-testid="qa-question"]').element.value).toBe('')
  })
})
