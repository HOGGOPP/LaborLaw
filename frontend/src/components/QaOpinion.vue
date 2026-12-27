<script setup>
import { computed, ref, useId } from 'vue'
import { ArrowDown, Collection, DocumentCopy, Guide, Link, Warning } from '@element-plus/icons-vue'
import QaBadge from './QaBadge.vue'

const props = defineProps({
  result: { type: Object, required: true },
  question: String,
  history: Boolean
})
const answer = computed(() => props.result.answer)
const selected = ref(null)
const sourceId = useId()

function citationKey(item) {
  if (item.chunkRefId != null && item.chunkRefId !== '') return `chunk:${item.chunkRefId}`
  // 历史记录不含片段 ID，同一法条可能在多条结论中被分别引用。
  const source = item.sourceTitle || item.sourceLabel || item.sourceUrl
  return JSON.stringify([source, item.articleNo || item.section || item.quote || item.citationNo])
}

const citations = computed(() => {
  if (!Array.isArray(props.result.citations)) return []
  const ordered = props.result.citations.map(item => ({
    citationNo: item.citationNo ?? item.citation_no,
    chunkRefId: item.chunkRefId ?? item.chunk_ref_id,
    documentVersionId: item.documentVersionId ?? item.document_version_id,
    sourceTitle: item.sourceTitle ?? item.source_title,
    sourceLabel: item.sourceLabel ?? item.source_label,
    articleNo: item.articleNo ?? item.article_no,
    section: item.section,
    quote: item.quote,
    sourceUrl: item.sourceUrl ?? item.source_url,
    relevanceScore: item.relevanceScore ?? item.relevance_score
  })).sort((a, b) => (a.citationNo ?? Infinity) - (b.citationNo ?? Infinity))

  const seen = new Set()
  return ordered.filter(item => {
    const key = citationKey(item)
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
})
const current = computed(() => citations.value[selected.value])
const sourceUrl = computed(() => {
  try {
    const url = new URL(current.value?.sourceUrl)
    if (['http:', 'https:'].includes(url.protocol)) return url.href
  } catch { /* 引用可以没有外部链接。 */ }
  return null
})
const sections = computed(() => [
  { title: '下一步建议', icon: Guide, list: 'ol', items: answer.value?.actionSteps },
  { title: '证据清单', icon: DocumentCopy, list: 'ul', items: answer.value?.evidenceChecklist },
  { title: '风险提示', icon: Warning, list: 'ul', items: answer.value?.cautions, risk: true }
].filter(section => section.items?.length))

function formatRelevance(value) {
  const score = typeof value === 'string' && value.trim() ? Number(value) : value
  return Number.isFinite(score) ? score.toFixed(4) : null
}

// 仅允许展示公开的引用字段，历史接口会省略版本和片段标识。
const traceRows = computed(() => citations.value.map(citation => [
  ['引用', citation.citationNo],
  ['文档版本 ID', citation.documentVersionId],
  ['片段 ID', citation.chunkRefId],
  ['相关度', formatRelevance(citation.relevanceScore)]
].filter(([, value]) => value != null && value !== '')).filter(row => row.some(([label]) => label !== '引用')))
</script>

<template>
  <article class="opinion" :class="{ panel: !history }" :data-status="result.status"
           :data-testid="history ? 'qa-history-item' : 'qa-answer'">
    <header class="opinion-heading" :role="history ? undefined : 'status'">
      <h3>{{ history ? question : '法律咨询意见单' }}</h3>
      <QaBadge :status="result.status" :has-citations="!!citations.length" />
    </header>
    <slot />
    <p v-if="!history && question" class="asked-question">{{ question }}</p>

    <section v-if="result.status === 'INSUFFICIENT'" class="boundary" data-testid="qa-insufficient" role="status">
      <h4>现有法律依据不足，已主动拦截</h4>
      <p>知识库中的材料无法直接支持结论。为避免模型编造答案，系统已停止作答。</p>
      <p>可以补充所在地区、关键时间和劳动关系，或向当地主管部门核实最新规定。</p>
    </section>
    <section v-else-if="result.status === 'REFUSED'" class="boundary" data-testid="qa-refused" role="status">
      <h4>已触发合规边界，系统主动拒答</h4>
      <p>请求超出劳动合同法律咨询范围。系统已在生成前拦截，不会协助伪造证据或编造法律依据。</p>
      <p>你可以改问如何整理真实的考勤记录、工资流水或沟通记录。</p>
    </section>
    <template v-else-if="result.status === 'COMPLETED'">
      <div v-if="answer?.conclusionSummary || citations.length" class="conclusion">
        <h4>核心结论</h4>
        <p v-if="answer?.conclusionSummary">{{ answer.conclusionSummary }}</p>
        <div v-if="citations.length" class="citation-chips" role="group" aria-label="核对法律依据">
          <button v-for="(citation, index) in citations" :key="index" type="button"
                  class="citation-chip" :aria-expanded="selected === index" :aria-controls="sourceId"
                  @click="selected = selected === index ? null : index">
            <Collection aria-hidden="true" />
            <span>
              <b v-if="citation.citationNo != null">[{{ citation.citationNo }}]</b>
              {{ citation.sourceTitle || citation.sourceLabel || '法律依据' }}
              <strong v-if="citation.articleNo">{{ citation.articleNo }}</strong>
            </span>
            <ArrowDown aria-hidden="true" />
          </button>
        </div>
        <div :id="sourceId" aria-live="polite">
          <section v-if="current" class="citation-original" :key="selected"
                   :data-testid="history ? 'qa-history-citation' : 'qa-citation'">
            <h4>{{ current.sourceTitle || current.sourceLabel || '法律依据' }} {{ current.articleNo }}</h4>
            <p v-if="current.section">{{ current.section }}</p>
            <blockquote v-if="current.quote">{{ current.quote }}</blockquote>
            <p v-else>此引用未附原文。</p>
            <a v-if="sourceUrl" :href="sourceUrl" target="_blank" rel="noopener noreferrer">
              查看来源 <Link aria-hidden="true" />
            </a>
          </section>
        </div>
      </div>
      <div v-if="sections.length" class="opinion-columns">
        <section v-for="section in sections" :key="section.title" :class="{ risk: section.risk }">
          <h4><component :is="section.icon" aria-hidden="true" />{{ section.title }}</h4>
          <component :is="section.list">
            <li v-for="(item, index) in section.items" :key="index">{{ item }}</li>
          </component>
        </section>
      </div>
    </template>

    <p v-if="answer?.disclaimer && ['COMPLETED', 'INSUFFICIENT', 'REFUSED'].includes(result.status)"
       class="qa-disclaimer">{{ answer.disclaimer }}</p>
    <details v-if="['COMPLETED', 'INSUFFICIENT'].includes(result.status)" class="trace" translate="no">
      <summary>查看检索与溯源详情 <ArrowDown aria-hidden="true" /></summary>
      <div class="trace-tags">
        <code>{{ result.status }}</code>
        <code v-if="Array.isArray(result.citations)">引用 {{ citations.length }} 条</code>
        <code v-if="typeof result.degraded === 'boolean'">{{ result.degraded ? '已降级' : '未降级' }}</code>
      </div>
      <div v-for="(row, index) in traceRows" :key="index" class="trace-tags">
        <code v-for="[label, value] in row" :key="label">{{ label }} {{ value }}</code>
      </div>
    </details>
  </article>
</template>
