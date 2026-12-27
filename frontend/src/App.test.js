import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import App from './App.vue'
import * as http from './api/http'
import * as knowledgeDocuments from './api/knowledgeDocuments'
import * as knowledgeSources from './api/knowledgeSources'
import * as qaHistory from './api/qaHistory'
import { saveQaSession } from './qa/sessionStore'

enableAutoUnmount(afterEach)

describe('App', () => {
  beforeEach(() => {
    history.replaceState(null, '', '/')
    sessionStorage.clear()
    vi.spyOn(http, 'getHealthStatus').mockResolvedValue({ status: 'ok' })
    vi.spyOn(knowledgeDocuments, 'getKnowledgeDocuments').mockResolvedValue({
      records: [], total: 0, current: 1, size: 10
    })
    vi.spyOn(knowledgeSources, 'getKnowledgeDocuments').mockResolvedValue({
      records: [{ id: 1, title: '劳动合同法', document_type: 'LAW', status: 'PUBLISHED' }],
      total: 1, current: 1, size: 10
    })
    vi.spyOn(knowledgeSources, 'getKnowledgeChunkRefs').mockResolvedValue({
      records: [{ id: 2, chunk_key: 'law-001', document_version_id: 1, chunk_no: 1, status: 'ACTIVE' }],
      total: 1, current: 1, size: 10
    })
    vi.spyOn(qaHistory, 'getQaSessionHistory').mockResolvedValue({
      records: [{
        answerId: 'answer-3',
        question: '未签劳动合同怎么办？',
        status: 'COMPLETED',
        answer: { conclusionSummary: '可以申请仲裁' },
        citations: [{ citationNo: 1, sourceTitle: '劳动合同法', quote: '应当订立书面劳动合同。' }]
      }],
      total: 1, current: 1, size: 10
    })
  })

  afterEach(() => {
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
  })

  it('only offers connected modules by default and blocks preview panes', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })
    await flushPromises()
    expect(wrapper.findAll('.nav-item span').map(item => item.text())).toEqual([
      '智能咨询', '法律依据库', '问答历史', '知识库管理'
    ])
    for (const view of ['review', 'feedback']) {
      wrapper.vm.activeView = view
      await wrapper.vm.$nextTick()
      expect(wrapper.find('.review-result, .placeholder-panel').exists()).toBe(false)
    }
  })

  it('only accepts visible module links on initial load and browser navigation', async () => {
    history.replaceState(null, '', '#/review')
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })
    expect(wrapper.get('[aria-current="page"]').text()).toBe('智能咨询')
    history.replaceState(null, '', '#/history')
    window.dispatchEvent(new Event('hashchange'))
    await flushPromises()
    expect(wrapper.get('[aria-current="page"]').text()).toBe('问答历史')
    expect(wrapper.get('[data-testid="qa-history"]').exists()).toBe(true)
  })

  it('opens the real legal sources page from the main navigation', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    wrapper.vm.activeView = 'sources'
    await wrapper.vm.$nextTick()
    await flushPromises()

    expect(wrapper.text()).toContain('法律依据库')
    await vi.waitFor(() => expect(wrapper.text()).toContain('知识文档'))
    expect(wrapper.text()).toContain('知识分片')
    await vi.waitFor(() => expect(wrapper.findAll('.law-catalog button')).toHaveLength(8))
    await wrapper.get('#tab-documents').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('劳动合同法')
    expect(wrapper.text()).not.toContain('待开发')
  })

  it('opens the real QA history page from the main navigation', async () => {
    saveQaSession({ sessionId: 'session-1', sessionToken: 'secret' })
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    wrapper.vm.activeView = 'history'
    await wrapper.vm.$nextTick()
    await flushPromises()

    expect(wrapper.text()).toContain('问答历史')
    expect(wrapper.text()).toContain('未签劳动合同怎么办？')
    expect(wrapper.text()).not.toContain('待开发')
  })

  it('mounts the real consultation view without demonstration answers', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="qa-consult"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('有什么劳动问题想咨询？')
    expect(wrapper.text()).not.toContain('人社部门劳动保障监察指引')
    expect(wrapper.text()).not.toContain('演示问题')
  })

  it('resets the retained consultation from the workspace header', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })
    await wrapper.get('.quick-list button').trigger('click')
    expect(wrapper.get('#qa-question').element.value).toContain('工伤')
    await wrapper.get('[data-testid="qa-new-session"]').trigger('click')
    expect(wrapper.get('#qa-question').element.value).toBe('')
  })

  it('keeps the consultation conversation mounted while navigating', async () => {
    const unmounted = vi.fn()
    const wrapper = mount(App, {
      global: {
        plugins: [ElementPlus],
        stubs: {
          QaConsultView: {
            template: '<section data-testid="qa-consult-stub" />',
            unmounted
          }
        }
      }
    })

    wrapper.vm.activeView = 'history'
    await wrapper.vm.$nextTick()
    await flushPromises()

    expect(unmounted).not.toHaveBeenCalled()
  })

  it('only shows feedback preview when VITE_SHOW_DEMO_MODULES is enabled', async () => {
    vi.stubEnv('VITE_SHOW_DEMO_MODULES', 'true')
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    expect(wrapper.findAll('.nav-item span').map(item => item.text())).toEqual([
      '智能咨询', '法律依据库', '问答历史', '反馈处理', '知识库管理'
    ])
    wrapper.vm.activeView = 'review'
    await wrapper.vm.$nextTick()
    expect(wrapper.find('[data-testid="contract-review"]').exists()).toBe(false)
    expect(wrapper.find('.review-result').exists()).toBe(false)
    wrapper.vm.activeView = 'feedback'
    await wrapper.vm.$nextTick()
    expect(wrapper.find('.placeholder-panel').exists()).toBe(true)
  })

  it('mounts ContractReviewView only when VITE_CONTRACT_REVIEW_ENABLED is enabled', async () => {
    vi.stubEnv('VITE_CONTRACT_REVIEW_ENABLED', 'true')
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    expect(wrapper.findAll('.nav-item span').map(item => item.text())).toEqual([
      '智能咨询', '合同审查', '法律依据库', '问答历史', '知识库管理'
    ])
    expect(wrapper.get('.nav-list').text()).not.toContain('反馈处理')

    location.hash = '#/review'
    window.dispatchEvent(new Event('hashchange'))
    await flushPromises()

    await vi.waitFor(() => expect(wrapper.find('[data-testid="contract-review"]').exists()).toBe(true))
    const sampleButtons = wrapper.findAll('.cr-samples button')
    expect(sampleButtons).toHaveLength(3)
    await sampleButtons[0].trigger('click')
    expect(wrapper.get('[data-testid="contract-text"]').element.value).toContain('虚构演示合同')
    expect(wrapper.text()).not.toContain('静态演示结果')
    expect(wrapper.find('.cr-report').exists()).toBe(false)

    location.hash = '#/consult'
    window.dispatchEvent(new Event('hashchange'))
    await flushPromises()
    expect(wrapper.get('[aria-current="page"]').text()).toBe('智能咨询')
  })


  it('opens the real knowledge document management page from the main navigation', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    const link = wrapper.get('a[href="#/admin"]')
    expect(link.text()).toBe('知识库管理')
    location.hash = link.attributes('href')
    window.dispatchEvent(new Event('hashchange'))
    await flushPromises()

    await vi.waitFor(() => expect(wrapper.text()).toContain('知识库文档管理'))
    expect(wrapper.text()).toContain('新增文档')
    expect(wrapper.text()).not.toContain('Total')
    expect(wrapper.text()).not.toContain('/page')
    expect(wrapper.text()).not.toContain('Go to')
  })
})
