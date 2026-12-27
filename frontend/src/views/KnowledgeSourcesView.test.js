import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus from 'element-plus'
import KnowledgeSourcesView from './KnowledgeSourcesView.vue'
import * as knowledgeSources from '../api/knowledgeSources'
import catalog from '../../../backend/src/main/resources/local-knowledge-manifest.json'

const documentRow = {
  id: 11,
  title: '中华人民共和国劳动合同法',
  document_type: 'LAW',
  issuing_authority: '全国人民代表大会常务委员会',
  status: 'PUBLISHED',
  created_at: '2026-07-21T10:00:00'
}

const chunkRow = {
  id: 21,
  chunk_key: 'law-001',
  document_version_id: 3,
  chunk_no: 1,
  section_path: '第一章 总则',
  article_no: '第一条',
  token_count: 128,
  status: 'ACTIVE',
  created_at: '2026-07-21T10:00:00'
}

async function openTables(wrapper) {
  await wrapper.get('#tab-documents').trigger('click')
  await flushPromises()
  await wrapper.get('#tab-chunks').trigger('click')
  await flushPromises()
}

describe('KnowledgeSourcesView', () => {
  beforeEach(() => {
    vi.spyOn(knowledgeSources, 'getKnowledgeDocuments').mockResolvedValue({
      records: [documentRow],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })
    vi.spyOn(knowledgeSources, 'getKnowledgeChunkRefs').mockResolvedValue({
      records: [chunkRow],
      total: 1,
      current: 1,
      size: 10,
      pages: 1
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('reads the eight bundled laws independently of metadata requests and highlights literal matches', async () => {
    const wrapper = mount(KnowledgeSourcesView, { global: { plugins: [ElementPlus] } })
    const entries = wrapper.findAll('.law-catalog button')
    expect(entries).toHaveLength(8)
    for (const [index, entry] of entries.entries()) {
      const law = catalog[index]
      const articles = JSON.parse(readFileSync(join(process.cwd(), '../request/data', law.file), 'utf8'))
      await entry.trigger('click')
      await vi.waitFor(() => expect(wrapper.findAll('.law-article')).toHaveLength(10))
      expect(wrapper.get('.law-page h3').text()).toBe(law.title)
      expect(wrapper.get('.reader-search [role="status"]').text()).toBe(`共 ${articles.length} 条`)
      expect(wrapper.get('.law-article blockquote').text()).toBe(articles[0].content)
      expect(wrapper.get('.law-article h4').text()).toBe('第一条')
    }
    await entries.find(button => button.text() === '工伤保险条例').trigger('click')
    await vi.waitFor(() => expect(wrapper.findAll('.law-article')).toHaveLength(10))
    const input = wrapper.get('.reader-search input')
    await input.setValue('认定')
    expect(wrapper.get('blockquote mark').text()).toBe('认定')
    await input.setValue('第17条')
    expect(wrapper.get('.law-article h4').text()).toContain('第十七条')
    await input.setValue('[.*<img>')
    expect(wrapper.find('.law-article').exists()).toBe(false)
    expect(wrapper.text()).toContain('没有匹配的条文')
    expect(knowledgeSources.getKnowledgeDocuments).not.toHaveBeenCalled()
    expect(knowledgeSources.getKnowledgeChunkRefs).not.toHaveBeenCalled()
  })

  it('renders Chinese tabs, query forms, tables and paged data', async () => {
    const wrapper = mount(KnowledgeSourcesView, {
      global: { plugins: [ElementPlus] }
    })

    await flushPromises()

    await openTables(wrapper)
    expect(wrapper.text()).toContain('法律依据库')
    expect(wrapper.text()).toContain('知识文档')
    expect(wrapper.text()).toContain('知识分片')
    expect(wrapper.text()).toContain('查询条件')
    expect(wrapper.text()).toContain('文档标题')
    expect(wrapper.text()).toContain('文档类型')
    expect(wrapper.text()).toContain('发布机构')
    expect(wrapper.text()).toContain('创建时间')
    expect(wrapper.text()).toContain('片段键')
    expect(wrapper.text()).toContain('文档版本ID')
    expect(wrapper.text()).toContain('片段序号')
    expect(wrapper.text()).toContain('Token数')
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('law-001')
    expect(wrapper.text()).not.toContain('标题(title)')
  })

  it('passes document filters and pagination params to the API', async () => {
    const wrapper = mount(KnowledgeSourcesView, {
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    wrapper.vm.docQueryForm.title = '劳动合同'
    wrapper.vm.docQueryForm.document_type = 'LAW'
    wrapper.vm.docQueryForm.status = 'PUBLISHED'
    await wrapper.vm.loadDocuments(2, 20)

    expect(knowledgeSources.getKnowledgeDocuments).toHaveBeenLastCalledWith({
      title: '劳动合同',
      document_type: 'LAW',
      status: 'PUBLISHED',
      pageNo: 2,
      pageSize: 20
    })
  })

  it('passes chunk filters and pagination params to the API', async () => {
    const wrapper = mount(KnowledgeSourcesView, {
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    wrapper.vm.chunkQueryForm.document_version_id = '3'
    wrapper.vm.chunkQueryForm.status = 'ACTIVE'
    wrapper.vm.chunkQueryForm.chunk_key = 'law'
    wrapper.vm.chunkQueryForm.section_path = '总则'
    await wrapper.vm.loadChunks(2, 20)

    expect(knowledgeSources.getKnowledgeChunkRefs).toHaveBeenLastCalledWith({
      document_version_id: 3,
      status: 'ACTIVE',
      chunk_key: 'law',
      section_path: '总则',
      pageNo: 2,
      pageSize: 20
    })
  })

  it('opens document and chunk detail dialogs when table rows are clicked', async () => {
    const wrapper = mount(KnowledgeSourcesView, {
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    await openTables(wrapper)
    const tables = wrapper.findAllComponents({ name: 'ElTable' })
    await tables[0].vm.$emit('row-click', documentRow)
    await tables[1].vm.$emit('row-click', chunkRow)
    await flushPromises()

    expect(wrapper.text()).toContain('文档详情')
    expect(wrapper.text()).toContain('知识分片详情')
    expect(wrapper.text()).toContain('中华人民共和国劳动合同法')
    expect(wrapper.text()).toContain('第一章 总则')
  })
})
