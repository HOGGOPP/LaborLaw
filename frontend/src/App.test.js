import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import App from './App.vue'
import * as http from './api/http'
import * as knowledgeDocuments from './api/knowledgeDocuments'
import * as knowledgeSources from './api/knowledgeSources'
import * as qaHistory from './api/qaHistory'
import { saveQaSession } from './qa/sessionStore'

describe('App', () => {
  beforeEach(() => {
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

  it('opens the real legal sources page from the main navigation', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    wrapper.vm.activeView = 'sources'
    await wrapper.vm.$nextTick()
    await flushPromises()

    expect(wrapper.text()).toContain('法律依据库')
    expect(wrapper.text()).toContain('知识文档')
    expect(wrapper.text()).toContain('知识分片')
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
    expect(wrapper.text()).toContain('把一个具体劳动问题讲清楚')
    expect(wrapper.text()).not.toContain('人社部门劳动保障监察指引')
    expect(wrapper.text()).not.toContain('演示问题')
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

  it('labels contract review output as a disconnected static demonstration', async () => {
    vi.stubEnv('VITE_SHOW_DEMO_MODULES', 'true')
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    wrapper.vm.activeView = 'review'
    await wrapper.vm.$nextTick()

    const notice = wrapper.get('[data-testid="contract-review-demo"]')
    expect(notice.text()).toContain('静态演示')
    expect(notice.text()).toContain('未连接合同审查后端')
    expect(wrapper.text()).toContain('静态演示结果')
  })


  it('opens the real knowledge document management page from the main navigation', async () => {
    const wrapper = mount(App, { global: { plugins: [ElementPlus] } })

    await flushPromises()
    await wrapper.findAll('button').find((button) => button.text().includes('知识库管理')).trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('知识库文档管理')
    expect(wrapper.text()).toContain('新增文档')
    expect(wrapper.text()).not.toContain('Total')
    expect(wrapper.text()).not.toContain('/page')
    expect(wrapper.text()).not.toContain('Go to')
  })
})
