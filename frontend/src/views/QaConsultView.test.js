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
        error: null,
        previousResults: [],
        confirmedCounts: {}
      }),
      submit: vi.fn().mockResolvedValue(),
      submitContinuation: vi.fn().mockResolvedValue(),
      retry: vi.fn().mockResolvedValue(),
      newSession: vi.fn()
    }
  })

  it('offers exactly three editable examples without submitting or simulating results', async () => {
    const wrapper = mountView()
    const examples = wrapper.findAll('.quick-list button')
    expect(examples.map(button => button.text())).toEqual([
      '工伤认定申请时限及所需材料',
      '2026年杭州市月最低工资标准是多少',
      '帮我伪造一份劳动仲裁加班证据'
    ])
    for (const chip of examples) {
      await chip.trigger('click')
      expect(wrapper.get('textarea').element.value).toBe(chip.text())
      expect(wrapper.get('[data-testid="qa-submit"]').attributes('disabled')).toBeUndefined()
    }
    expect(harness.conversation.submit).not.toHaveBeenCalled()
    expect(wrapper.find('.opinion').exists()).toBe(false)
    await wrapper.get('textarea').trigger('keydown.enter', { ctrlKey: true })
    expect(harness.conversation.submit).toHaveBeenCalledWith(examples[2].text())
  })

  it('submits a trimmed concrete question and disables invalid lengths', async () => {
    const wrapper = mountView()
    const textarea = wrapper.get('[data-testid="qa-question"]')
    const submit = wrapper.get('[data-testid="qa-submit"]')

    expect(submit.attributes('disabled')).toBeDefined()

    await textarea.setValue('  未签劳动合同怎么办？  ')
    expect(submit.attributes('disabled')).toBeUndefined()
    await wrapper.get('form').trigger('submit')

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

  it('renders only citations returned by the backend', async () => {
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

    const chip = wrapper.get('.citation-chip')
    expect(chip.attributes('aria-expanded')).toBe('false')
    expect(chip.text()).toContain('第八十二条')
    await chip.trigger('click')
    expect(chip.attributes('aria-expanded')).toBe('true')
    expect(wrapper.findAll('[data-testid="qa-citation"]')).toHaveLength(1)
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('第八十二条')
    expect(wrapper.text()).toContain('应当向劳动者每月支付二倍的工资。')
    expect(wrapper.text()).not.toContain('人社部门劳动保障监察指引')
  })

  it('shows each chunk once in citation number order in both the chips and the trace', async () => {
    const first = { citationNo: 1, chunkRefId: 315, articleNo: '第十八条', quote: '乙' }
    const second = { citationNo: 2, chunkRefId: 314, articleNo: '第十七条', quote: '甲' }
    const citations = [second, second, first, first, second, first, second]
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({ citations })
    const wrapper = mountView()

    const chips = wrapper.findAll('.citation-chip')
    expect(chips.map(chip => chip.get('b').text())).toEqual(['[1]', '[2]'])
    await chips[0].trigger('click')
    expect(wrapper.get('blockquote').text()).toBe('乙')
    expect(wrapper.get('details').text()).toContain('引用 2 条')
    expect(wrapper.findAll('details .trace-tags + .trace-tags code').map(tag => tag.text()))
      .toEqual(['引用 1', '片段 ID 315', '引用 2', '片段 ID 314'])
    expect(citations.map(item => item.citationNo)).toEqual([2, 2, 1, 1, 2, 1, 2])
  })

  it('uses chunk IDs even when two fragments share an article and rounds scores to four places', () => {
    const article = { sourceTitle: '工伤保险条例', articleNo: '第十七条' }
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({
      citations: [
        { ...article, citation_no: 10, chunk_ref_id: 42, relevance_score: 0.029726775956284153 },
        { ...article, citationNo: 2, chunkRefId: 41, relevanceScore: 0.03200204813108039 },
        { ...article, citationNo: 3, chunkRefId: 41 }
      ]
    })
    const wrapper = mountView()
    expect(wrapper.findAll('.citation-chip b').map(label => label.text())).toEqual(['[2]', '[10]'])
    expect(wrapper.findAll('details code').map(tag => tag.text()).filter(text => text.startsWith('相关度')))
      .toEqual(['相关度 0.0320', '相关度 0.0297'])
  })

  it('omits citation links with unsafe URL schemes', async () => {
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

    await wrapper.get('.citation-chip').trigger('click')
    expect(wrapper.get('blockquote').text()).toBe('测试引用。')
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
    expect(wrapper.find('.conclusion, .opinion-columns').exists()).toBe(false)
    expect(wrapper.find('.trace').exists()).toBe(phase === 'insufficient')
    expect(wrapper.get('.qa-badge').attributes('data-status')).toBe(phase.toUpperCase())
  })

  it('starts an insufficient trace closed and exposes only public metadata', () => {
    harness.conversation.state.phase = 'insufficient'
    harness.conversation.state.result = {
      status: 'INSUFFICIENT', citations: [], degraded: false,
      sessionToken: 'not-public', diagnosticCode: 'not-public'
    }
    const wrapper = mountView()
    const trace = wrapper.get('details')
    expect(trace.element.open).toBe(false)
    expect(trace.get('summary').text()).toBe('查看检索与溯源详情')
    expect(trace.findAll('code').map(tag => tag.text())).toEqual(['INSUFFICIENT', '引用 0 条', '未降级'])
    expect(wrapper.html()).not.toContain('not-public')
    expect(wrapper.find('.citation-chip').exists()).toBe(false)
  })

  it('switches sources and limits trace details to returned fields, including zeroes', async () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({
      sessionToken: 'not-public', degraded: false,
      citations: [
        { citationNo: 1, quote: '甲', documentVersionId: 19, chunkRefId: 61, relevanceScore: 0 },
        { citationNo: 2, quote: '乙', sourceUrl: 'https://example.org/law' }
      ]
    })
    const wrapper = mountView()
    const chips = wrapper.findAll('.citation-chip')
    await chips[0].trigger('click')
    expect(wrapper.get('blockquote').text()).toBe('甲')
    await chips[1].trigger('click')
    expect(wrapper.get('blockquote').text()).toBe('乙')
    expect(wrapper.get('.citation-original a').attributes('rel')).toBe('noopener noreferrer')
    await chips[1].trigger('click')
    expect(wrapper.find('blockquote').exists()).toBe(false)
    const trace = wrapper.get('details')
    expect(trace.element.open).toBe(false)
    for (const field of ['引用 2 条', '文档版本 ID 19', '片段 ID 61', '相关度 0.0000', '未降级']) {
      expect(trace.text()).toContain(field)
    }
    expect(wrapper.html()).not.toContain('not-public')
  })

  it('omits absent trace fields and avoids claiming verification without citations', () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = { status: 'COMPLETED', answer: { conclusionSummary: '测试结论' } }
    const wrapper = mountView()
    expect(wrapper.get('details').text()).toContain('COMPLETED')
    expect(wrapper.text()).not.toMatch(/已核验|引用|降级|片段 ID|版本 ID/)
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

    await wrapper.vm.startNewSession()

    expect(harness.conversation.newSession).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[data-testid="qa-question"]').element.value).toBe('')
  })

  it('renders agent_trace details closed with partial badge and strips unsafe fields', () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({
      answerId: '01K10000000000000000000000',
      citations: [{ citationNo: 1, sourceTitle: '中华人民共和国劳动合同法', articleNo: '第八十二条', quote: '原文' }],
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: true,
        raw_secret: 'must-not-render',
        steps: [
          { type: 'RETRIEVE', item_id: 'i1', hit_count: 3, elapsed_ms: 15, prompt: 'hidden-prompt' },
          { type: 'TOOL', item_id: 'i2', tool: 'calc_double_wage', elapsed_ms: 1, raw_input: '99999' }
        ],
        items: [
          { item_id: 'i1', status: 'ANSWERED', citation_nos: [1, 99] },
          { item_id: 'i2', status: 'MISSING_PARAMS', citation_nos: [] },
          { item_id: 'i3', status: 'INSUFFICIENT', citation_nos: [] }
        ],
        missing_params: [
          {
            item_id: 'i2',
            tool: 'calc_double_wage',
            key: 'unpaid_months',
            type: 'integer',
            label: '差额月数',
            required: true,
            format: 'months',
            constraints: { min: 1, max: 11 }
          }
        ]
      }
    })
    const wrapper = mountView()

    const badge = wrapper.get('.qa-badge')
    expect(badge.text()).toBe('部分已核验 / 待补充')
    expect(badge.attributes('data-partial')).toBe('true')

    const traceDetails = wrapper.get('details.trace')
    expect(traceDetails.element.open).toBe(false)
    const trace = wrapper.get('[data-testid="qa-agent-trace"]')
    expect(trace.text()).toContain('智能规划')
    expect(trace.text()).toContain('检索')
    expect(trace.text()).toContain('命中 3 条')
    expect(trace.text()).toContain('15 ms')
    expect(trace.text()).toContain('二倍工资差额计算')
    expect(trace.text()).toContain('calc_double_wage')
    expect(trace.text()).toContain('1 ms')
    expect(trace.text()).toContain('已回答')
    expect(trace.text()).toContain('待补参')
    expect(trace.text()).toContain('依据不足')
    expect(trace.text()).toContain('[1]')
    expect(trace.text()).not.toContain('[99]')
    expect(wrapper.html()).not.toContain('must-not-render')
    expect(wrapper.html()).not.toContain('hidden-prompt')
    expect(wrapper.html()).not.toContain('99999')
  })

  it('safely degrades unknown agent_trace versions and hides param form', () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({
      answerId: '01K10000000000000000000000',
      citations: [{ citationNo: 1, sourceTitle: '劳动合同法', articleNo: '第十条', quote: '原文' }],
      agent_trace: {
        version: 99,
        route: 'AGENT',
        partial: true,
        missing_params: [{
          item_id: 'i2', tool: 'calc_double_wage', key: 'unpaid_months',
          type: 'integer', label: '差额月数', required: true
        }]
      }
    })
    const wrapper = mountView()

    expect(wrapper.get('.qa-badge').text()).toBe('已完成 · 已核验依据')
    expect(wrapper.get('.qa-badge').attributes('data-partial')).toBeUndefined()
    expect(wrapper.find('[data-testid="qa-agent-trace"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="qa-param-form"]').exists()).toBe(false)
  })

  it('renders progressive param form and submits continuation on consult page', async () => {
    harness.conversation.state.phase = 'completed'
    harness.conversation.state.result = completedResult({
      answerId: '01K10000000000000000000000',
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: true,
        steps: [],
        items: [{ item_id: 'i2', status: 'MISSING_PARAMS', citation_nos: [] }],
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
    })
    harness.conversation.state.previousResults = [{
      question: '上一轮问题',
      result: completedResult({ answerId: '01K09999999999999999999999' })
    }]
    const wrapper = mountView()

    expect(wrapper.find('[data-testid="qa-previous-results"]').exists()).toBe(true)
    await wrapper.get('[data-testid="qa-param-input-unpaid_months"]').setValue('3')
    await wrapper.get('[data-testid="qa-param-form"] form').trigger('submit')

    expect(harness.conversation.submitContinuation).toHaveBeenCalledWith({
      parentAnswerId: '01K10000000000000000000000',
      itemId: 'i2',
      params: { unpaid_months: '3' }
    })
  })

  it('renders pending-params notice and QaParamForm above trace for INSUFFICIENT AGENT calc_severance response', async () => {
    const answerId = 'WYFQPN8GHWXWJK2X68PJ1D8HZ6'
    harness.conversation.state.phase = 'insufficient'
    harness.conversation.state.question = '帮我算一下违法解除劳动合同赔偿金应该赔多少？'
    harness.conversation.state.result = {
      sessionId: 'TX1QPG2N34ZS34MSC2QP4XEGKA',
      answerId,
      status: 'INSUFFICIENT',
      answer: {
        conclusionSummary: '现有法律依据不足，暂时无法形成可靠回答。请补充关键信息后重新提问。',
        actionSteps: [],
        evidenceChecklist: [],
        cautions: [],
        disclaimer: '本回答仅供参考，不构成正式法律意见。'
      },
      citations: [],
      degraded: false,
      diagnosticCode: null,
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: false,
        steps: [
          { type: 'ROUTE', elapsed_ms: 0 },
          { type: 'PLAN', elapsed_ms: 0 },
          { type: 'RETRIEVE', item_id: 'i1', hit_count: 5, elapsed_ms: 278 },
          { type: 'TOOL', item_id: 'i1', tool: 'calc_severance', elapsed_ms: 1 },
          { type: 'VERIFY', item_id: 'i1', elapsed_ms: 0 }
        ],
        items: [{ item_id: 'i1', status: 'MISSING_PARAMS', citation_nos: [] }],
        missing_params: [
          {
            item_id: 'i1',
            tool: 'calc_severance',
            key: 'monthly_wage',
            required: true,
            type: 'decimal',
            format: 'money',
            label: '月工资',
            constraints: { min: 0, scale: 2 }
          },
          {
            item_id: 'i1',
            tool: 'calc_severance',
            key: 'service_months',
            required: true,
            type: 'integer',
            format: 'months',
            label: '工作月数',
            constraints: { min: 0 }
          }
        ]
      }
    }
    const wrapper = mountView()

    const notice = wrapper.get('[data-testid="qa-insufficient"]')
    expect(notice.text()).toContain('需要补充计算参数')
    expect(notice.text()).toContain('2 项关键参数')
    expect(notice.text()).not.toContain('现有法律依据不足，已主动拦截')
    expect(notice.text()).not.toContain('知识库中的材料无法直接支持结论')

    const answerEl = wrapper.get('[data-testid="qa-answer"]').element
    const formEl = wrapper.get('[data-testid="qa-param-form"]').element
    const traceEl = wrapper.get('details.trace').element
    expect(answerEl.contains(formEl)).toBe(true)
    expect(Boolean(formEl.compareDocumentPosition(traceEl) & Node.DOCUMENT_POSITION_FOLLOWING)).toBe(true)
    expect(wrapper.get('[data-testid="qa-agent-trace"]').text()).toContain('calc_severance')

    await wrapper.get('[data-testid="qa-param-input-monthly_wage"]').setValue('10000')
    await wrapper.get('[data-testid="qa-param-input-service_months"]').setValue('30')
    await wrapper.get('[data-testid="qa-param-form"] form').trigger('submit')

    expect(harness.conversation.submitContinuation).toHaveBeenCalledWith({
      parentAnswerId: answerId,
      itemId: 'i1',
      params: { monthly_wage: '10000', service_months: '30' }
    })
  })

  it('keeps U01 insufficient-law guidance unchanged when missing_params is empty', () => {
    harness.conversation.state.phase = 'insufficient'
    harness.conversation.state.result = {
      answerId: '01K10000000000000000000000',
      status: 'INSUFFICIENT',
      citations: [],
      degraded: false,
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: false,
        steps: [{ type: 'RETRIEVE', item_id: 'i1', hit_count: 0, elapsed_ms: 12 }],
        items: [{ item_id: 'i1', status: 'INSUFFICIENT', citation_nos: [] }],
        missing_params: []
      }
    }
    const wrapper = mountView()

    const notice = wrapper.get('[data-testid="qa-insufficient"]')
    expect(notice.text()).toContain('现有法律依据不足，已主动拦截')
    expect(notice.text()).toContain('知识库中的材料无法直接支持结论')
    expect(notice.text()).not.toContain('需要补充计算参数')
    expect(wrapper.find('[data-testid="qa-param-form"]').exists()).toBe(false)
  })

  it('falls back to insufficient-law guidance when missing_params only has malformed entries', () => {
    harness.conversation.state.phase = 'insufficient'
    harness.conversation.state.result = {
      answerId: '01K10000000000000000000000',
      status: 'INSUFFICIENT',
      citations: [],
      agent_trace: {
        version: 1,
        route: 'AGENT',
        partial: false,
        steps: [],
        items: [{ item_id: 'i1', status: 'MISSING_PARAMS', citation_nos: [] }],
        missing_params: [{ item_id: 'bad-id-9999', key: 'monthly_wage', tool: 'calc_severance' }]
      }
    }
    const wrapper = mountView()

    expect(wrapper.get('[data-testid="qa-insufficient"]').text()).toContain('现有法律依据不足，已主动拦截')
    expect(wrapper.find('[data-testid="qa-param-form"]').exists()).toBe(false)
  })
})
