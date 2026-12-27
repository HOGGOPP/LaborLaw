import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import partial from '../../../backend/src/test/resources/contract/fixtures/sample-report-partial.json'
import pass from '../../../backend/src/test/resources/contract/fixtures/sample-report-pass.json'
import insufficient from '../../../backend/src/test/resources/contract/fixtures/sample-report-insufficient.json'
import http from '../api/http'
import ContractReviewView from './ContractReviewView.vue'

vi.mock('../api/http', () => ({ default: { post: vi.fn() } }))
enableAutoUnmount(afterEach)
beforeEach(() => {
  http.post.mockReset()
})
afterEach(() => vi.restoreAllMocks())

const draft = '仅供测试的未脱敏输入'
const submit = '[data-testid="contract-submit"]'
const report = '[data-testid="contract-report"]'
const trace = '[data-testid="contract-trace"]'

async function withReport(response, full = false) {
  const wrapper = mount(ContractReviewView, { attachTo: document.body })
  http.post.mockResolvedValue(response)
  await wrapper.get('textarea').setValue(draft)
  if (full) await wrapper.get('[value="FULL"]').setValue()
  await wrapper.get(submit).trigger('click')
  await flushPromises()
  return wrapper
}

describe('合同审查输入', () => {
  it('默认片段，三份样例仅填充可编辑文本，点击才提交，切换范围使旧报告失效', async () => {
    const write = vi.spyOn(Storage.prototype, 'setItem')
    const samples = ['甲', '乙', '丙'].map(label => ({ label, text: label + '样例文本' }))
    const wrapper = mount(ContractReviewView, { props: { samples } })
    const input = wrapper.get('textarea')
    expect(wrapper.get('[value="EXCERPT"]').element.checked).toBe(true)
    expect(wrapper.get(submit).element.disabled).toBe(true)
    const buttons = wrapper.findAll('.cr-samples button')
    expect(buttons).toHaveLength(3)
    for (const [i, button] of buttons.entries()) {
      await button.trigger('click')
      expect(input.element.value).toBe(samples[i].text)
    }
    await input.setValue('  修改的样例\n')
    expect(wrapper.find(report).exists()).toBe(false)
    expect(http.post).not.toHaveBeenCalled()
    http.post.mockResolvedValue(pass)
    await wrapper.get(submit).trigger('click')
    await flushPromises()
    expect(http.post.mock.calls[0][1]).toMatchObject({ text: '  修改的样例\n', scope: 'EXCERPT' })
    expect(wrapper.get(report).text()).toContain('合同片段')
    expect(wrapper.get('.cr-badges').text()).toBe('通过')
    await wrapper.get('[value="FULL"]').setValue()
    expect(wrapper.find(report).exists()).toBe(false)
    await wrapper.get('.cr-clear').trigger('click')
    expect(input.element.value).toBe('')
    expect(wrapper.get('[value="EXCERPT"]').element.checked).toBe(true)
    expect(write).not.toHaveBeenCalled()
  })

  it('空白或超码点上限时禁用提交，边界可用', async () => {
    const wrapper = mount(ContractReviewView)
    const input = wrapper.get('textarea')
    await input.setValue(' \n ')
    expect(wrapper.get(submit).element.disabled).toBe(true)
    await input.setValue('𠮷'.repeat(20000))
    expect(wrapper.get(submit).element.disabled).toBe(false)
    await input.setValue('𠮷'.repeat(20001))
    expect(wrapper.get(submit).element.disabled).toBe(true)
    expect(wrapper.get('[role="alert"]').text()).toContain('20,000')
    expect(http.post).not.toHaveBeenCalled()
  })

  it('选择和拖放均先预览，文件名、路径和附件不进入请求', async () => {
    const wrapper = mount(ContractReviewView)
    const picker = wrapper.get('input[type=file]')
    const editor = wrapper.get('.cr-editor')
    await editor.trigger('drop', { dataTransfer: { files: [new File(['fake'], 'a.pdf')] } })
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('.txt')
    Object.defineProperty(picker.element, 'files', { value: [new File(['A文本'], 'private.txt')] })
    await picker.trigger('change')
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('A文本')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    await editor.trigger('drop', { dataTransfer: { files: [new File([' B文本\r\n'], 'private.md')] } })
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe(' B文本\n')
    expect(http.post).not.toHaveBeenCalled()
    http.post.mockResolvedValue(pass)
    await wrapper.get('[value="FULL"]').setValue()
    await wrapper.get(submit).trigger('click')
    expect(http.post.mock.calls[0][1]).toEqual({
      clientRequestId: expect.any(String), text: ' B文本\r\n', scope: 'FULL', jurisdictionCode: 'CN'
    })
  })

  it('文件读取期间离开页面，迟到的预览不会恢复原文', async () => {
    let finish
    const bytes = new Promise(resolve => { finish = resolve })
    const wrapper = mount(ContractReviewView)
    const file = { name: 'private.txt', size: 5, arrayBuffer: () => bytes }
    await wrapper.get('.cr-editor').trigger('drop', { dataTransfer: { files: [file] } })
    expect(wrapper.get('textarea').element.readOnly).toBe(true)
    window.dispatchEvent(new Event('pagehide'))
    finish(new TextEncoder().encode('hello'))
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('')
    expect(http.post).not.toHaveBeenCalled()
  })

  it('请求期间禁止重复提交，取消、清空后忽略迟到的结果', async () => {
    let finish
    http.post.mockReturnValue(new Promise(resolve => { finish = resolve }))
    const wrapper = mount(ContractReviewView)
    await wrapper.get('textarea').setValue(draft)
    await wrapper.get(submit).trigger('click')
    expect(wrapper.get(submit).element.disabled).toBe(true)
    expect(wrapper.get('textarea').element.readOnly).toBe(true)
    await wrapper.get(submit).trigger('click')
    expect(http.post).toHaveBeenCalledTimes(1)
    await wrapper.get('.cr-clear').trigger('click')
    expect(http.post.mock.calls[0][2].signal.aborted).toBe(true)
    finish(pass)
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('')
    expect(wrapper.find(report).exists()).toBe(false)
  })

  it('只显示安全的错误消息，修改后允许重试，离开页面清空原文和报告', async () => {
    http.post.mockRejectedValueOnce({ response: { data: { message: 'secret', data: { errorCode: 'PRIVACY_BLOCKED' } } } })
    const wrapper = await withReport(pass)
    expect(wrapper.get('[role="alert"]').text()).toContain('脱敏')
    expect(wrapper.text()).not.toContain('secret')
    await wrapper.get('textarea').setValue('已修改')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    await wrapper.get(submit).trigger('click')
    await flushPromises()
    expect(wrapper.find(report).exists()).toBe(true)
    window.dispatchEvent(new Event('pagehide'))
    await flushPromises()
    expect(wrapper.get('textarea').element.value).toBe('')
    expect(wrapper.find(report).exists()).toBe(false)
  })
})

describe('合同审查报告', () => {
  it('分组展示部分结果、脱敏段落及法条胶囊，轨迹默认收起', async () => {
    const wrapper = await withReport(partial)
    const result = wrapper.get(report)
    expect(result.text()).not.toContain(draft)
    expect(result.text()).toContain(partial.disclaimer)
    expect(result.get('.cr-badges').text()).toContain('部分完成')
    expect(result.get('.cr-badges').text()).toContain('高风险')
    expect(result.findAll('.cr-item[data-level=HIGH]')).toHaveLength(2)
    expect(result.get('.cr-clauses').isVisible()).toBe(false)
    await result.get('.cr-disclosure button').trigger('click')
    expect(result.get('.cr-clauses').isVisible()).toBe(true)
    expect(result.get('.cr-clauses').text()).toContain(partial.clauses[1].redactedExcerpt)
    expect(result.get('.cr-quote').isVisible()).toBe(false)
    await result.get('.cr-chip').trigger('click')
    expect(result.get('.cr-chip').attributes('aria-expanded')).toBe('true')
    const quote = result.get('.cr-quote')
    expect(quote.isVisible()).toBe(true)
    for (const value of ['中华人民共和国劳动合同法', '第十九条第1款', '1001', '2013-07-01', partial.citations[0].quote]) {
      expect(quote.text()).toContain(value)
    }
    const details = wrapper.get(trace)
    expect(details.element.open).toBe(false)
    await details.get('summary').trigger('click')
    expect(details.element.open).toBe(true)
    for (const value of ['EXTRACT', 'REVIEW', 'AUDIT', '1320 ms', '输入 3', '输出 2', 'INSUFFICIENT_EVIDENCE', '[1] [2]']) {
      expect(details.text()).toContain(value)
    }
    await wrapper.get('textarea').setValue('其他合同')
    expect(wrapper.find(report).exists()).toBe(false)
  })

  it('仅在完整合同中展示核验过的缺失项，处理无对应合同段落的情况', async () => {
    const issue = { ...pass.issues[0], clauseId: null, ruleId: 'MISSING_SOCIAL_INSURANCE', level: 'MISSING' }
    const wrapper = await withReport({ ...pass, issues: [issue], overallLevel: 'MISSING' }, true)
    expect(wrapper.get('.cr-group h4').text()).toContain('缺失必备条款')
    expect(wrapper.get('.cr-item h5').text()).toContain('社会保险')
  })

  it.each([
    ['UNVERIFIED', 'LOW'], ['UNVERIFIED', 'MISSING'], ['UNVERIFIED', null],
    ['VERIFIED', null], ['VERIFIED', undefined]
  ])('界面把 %s / %s 一律显示为未核验，不能显示低风险或已核缺失', async (verificationStatus, level) => {
    const issue = { ...partial.issues[2], verificationStatus, level }
    if (level === undefined) delete issue.level
    const wrapper = await withReport({ ...partial, issues: [partial.issues[0], issue] }, true)
    expect(wrapper.get('.cr-item[data-level=UNVERIFIED]').text()).toContain('待补证')
    expect(wrapper.get(report).text()).toContain('未核验')
    expect(wrapper.get(report).text()).not.toMatch(/低风险|缺失必备条款/)
    expect(wrapper.get('.cr-group h4').text()).toContain('1 项')
  })

  it('证据不足时不显示确定结论，未知轨迹版本不显示', async () => {
    const wrapper = await withReport({ ...insufficient, review_trace: { ...insufficient.review_trace, version: 2 } })
    expect(wrapper.get('.cr-badges').text()).toBe('证据不足')
    expect(wrapper.find('.cr-chip').exists()).toBe(false)
    expect(wrapper.find(trace).exists()).toBe(false)
    expect(wrapper.get(report).text()).not.toMatch(/低风险|中风险|高风险|通过/)
  })

  it('只以纯文本呈现结果，下载本地脱敏 Markdown 并调用打印', async () => {
    const wrapper = await withReport({ ...pass, summary: '<img src=x> https://example.org' })
    expect(wrapper.get(report).find('a, img, script').exists()).toBe(false)
    const create = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:test')
    const revoke = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const print = vi.spyOn(window, 'print').mockImplementation(() => {})
    const [download, pdf] = wrapper.findAll('.cr-actions button')
    vi.useFakeTimers()
    try {
      await download.trigger('click')
      expect(click).toHaveBeenCalledOnce()
      const [blob] = create.mock.calls[0]
      const markdown = await blob.text()
      expect(markdown).not.toContain(draft)
      expect(markdown).not.toContain('<img')
      expect(markdown).toContain(pass.citations[0].quote)
      vi.runAllTimers()
      expect(revoke).toHaveBeenCalledWith('blob:test')
      await pdf.trigger('click')
      expect(print).toHaveBeenCalledOnce()
      expect(http.post).toHaveBeenCalledOnce()
    } finally {
      vi.useRealTimers()
    }
  })
})
