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

const SAFE_ITEM_ID = /^(?:i|q|item[-_]?)[1-9][0-9]{0,2}$/
const ROUTE_LABELS = {
  FAST_PATH: '直达',
  AGENT: '智能规划'
}
const STEP_LABELS = {
  ROUTE: '路由',
  PLAN: '规划',
  RETRIEVE: '检索',
  TOOL: '工具',
  VERIFY: '核验',
  GENERATE: '生成',
  FALLBACK: '回退'
}
const TOOL_LABELS = {
  calc_double_wage: '二倍工资差额计算',
  calc_severance: '经济补偿金计算',
  calc_deadline: '法定时限计算'
}
const ITEM_STATUS_LABELS = {
  ANSWERED: '已回答',
  MISSING_PARAMS: '待补参',
  INSUFFICIENT: '依据不足',
  REFUSED: '已拒答',
  FAILED: '核验失败'
}

function safeItemId(value) {
  return typeof value === 'string' && SAFE_ITEM_ID.test(value) ? value : null
}

function formatElapsed(value) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0
    ? `${Math.round(value)} ms`
    : null
}

const publicCitationNos = computed(() => new Set(
  citations.value
    .map(item => item.citationNo)
    .filter(no => Number.isInteger(no) && no > 0)
))

// 仅接受契约版本 1 的公开轨迹投影，缺失或未知版本自动降级。
const agentTrace = computed(() => {
  const raw = props.result?.agent_trace
  if (!raw || typeof raw !== 'object' || Array.isArray(raw) || raw.version !== 1) return null

  const routeLabel = ROUTE_LABELS[raw.route] || null
  const steps = Array.isArray(raw.steps)
    ? raw.steps.map(step => {
        if (!step || typeof step !== 'object' || !STEP_LABELS[step.type]) return null
        const toolName = Object.prototype.hasOwnProperty.call(TOOL_LABELS, step.tool) ? step.tool : null
        const hitCount = step.type === 'RETRIEVE' && Number.isInteger(step.hit_count) && step.hit_count >= 0
          ? step.hit_count
          : null
        return {
          type: step.type,
          label: STEP_LABELS[step.type],
          itemId: safeItemId(step.item_id),
          toolName,
          toolLabel: toolName ? TOOL_LABELS[toolName] : null,
          hitCount,
          elapsedText: formatElapsed(step.elapsed_ms)
        }
      }).filter(Boolean)
    : []

  const items = Array.isArray(raw.items)
    ? raw.items.map(item => {
        if (!item || typeof item !== 'object' || !ITEM_STATUS_LABELS[item.status]) return null
        const itemId = safeItemId(item.item_id)
        if (!itemId) return null
        const citationNos = Array.isArray(item.citation_nos)
          ? item.citation_nos.filter(no => Number.isInteger(no) && no > 0 && publicCitationNos.value.has(no))
          : []
        return {
          itemId,
          status: item.status,
          statusLabel: ITEM_STATUS_LABELS[item.status],
          citationNos
        }
      }).filter(Boolean)
    : []

  const missingCount = Array.isArray(raw.missing_params)
    ? raw.missing_params.filter(param => (
        param && typeof param === 'object'
        && typeof param.item_id === 'string' && SAFE_ITEM_ID.test(param.item_id)
        && typeof param.key === 'string' && param.key.trim()
      )).length
    : 0
  if (!routeLabel && !steps.length && !items.length && !missingCount && raw.partial !== true) return null

  return {
    route: raw.route,
    routeLabel,
    partial: raw.partial === true,
    steps,
    items,
    missingCount
  }
})

const isPartial = computed(() => props.result.status === 'COMPLETED' && agentTrace.value?.partial === true)
const needsParams = computed(() => props.result.status === 'INSUFFICIENT' && (agentTrace.value?.missingCount ?? 0) > 0)
</script>

<template>
  <article class="opinion" :class="{ panel: !history }" :data-status="result.status"
           :data-testid="history ? 'qa-history-item' : 'qa-answer'">
    <header class="opinion-heading" :role="history ? undefined : 'status'">
      <h3>{{ history ? question : '法律咨询意见单' }}</h3>
      <QaBadge :status="result.status" :has-citations="!!citations.length" :partial="isPartial" />
    </header>
    <slot />
    <p v-if="!history && question" class="asked-question">{{ question }}</p>

    <section v-if="result.status === 'INSUFFICIENT' && needsParams"
             class="boundary qa-boundary-params" data-testid="qa-insufficient" role="status">
      <h4>{{ history ? '需要补充计算参数（历史记录只读）' : '需要补充计算参数' }}</h4>
      <p v-if="history">
        该次咨询待补充 {{ agentTrace.missingCount }} 项计算参数。历史记录仅作展示，请返回智能咨询重新提问以继续计算。
      </p>
      <p v-else>
        当前问题涉及金额或期限核算，请补充下方 {{ agentTrace.missingCount }} 项关键参数后由服务端完成核验与计算。
      </p>
    </section>
    <section v-else-if="result.status === 'INSUFFICIENT'" class="boundary" data-testid="qa-insufficient" role="status">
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

    <slot name="param-form" />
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
      <section v-if="agentTrace" class="agent-trace" data-testid="qa-agent-trace" aria-label="执行轨迹">
        <div v-if="agentTrace.routeLabel || agentTrace.partial || (history && agentTrace.missingCount > 0)" class="trace-row">
          <span class="trace-label">路由模式</span>
          <span v-if="agentTrace.routeLabel" class="trace-route-tag" :data-route="agentTrace.route">{{ agentTrace.routeLabel }}</span>
          <span v-if="agentTrace.partial" class="trace-partial-tag">部分已核验</span>
          <span v-if="history && agentTrace.missingCount > 0" class="trace-hint">
            待补参 {{ agentTrace.missingCount }} 项（历史记录只读）
          </span>
        </div>
        <div v-if="agentTrace.steps.length" class="trace-row">
          <span class="trace-label">执行步骤</span>
          <ol class="trace-steps">
            <li v-for="(step, index) in agentTrace.steps" :key="index" :data-step-type="step.type">
              <strong>{{ step.label }}</strong>
              <span v-if="step.itemId" class="trace-item-id">{{ step.itemId }}</span>
              <span v-if="step.hitCount != null">命中 {{ step.hitCount }} 条</span>
              <span v-if="step.toolLabel">{{ step.toolLabel }} <code class="trace-tool-code">{{ step.toolName }}</code></span>
              <span v-if="step.elapsedText" class="trace-elapsed">{{ step.elapsedText }}</span>
            </li>
          </ol>
        </div>
        <div v-if="agentTrace.items.length" class="trace-row">
          <span class="trace-label">分项核验</span>
          <ul class="trace-items">
            <li v-for="item in agentTrace.items" :key="item.itemId" :data-item-status="item.status">
              <span class="trace-item-id">{{ item.itemId }}</span>
              <span class="trace-item-status" :data-item-status="item.status">{{ item.statusLabel }}</span>
              <span v-if="item.citationNos.length" class="trace-item-cites">
                依据 {{ item.citationNos.map(no => `[${no}]`).join(' ') }}
              </span>
            </li>
          </ul>
        </div>
      </section>
    </details>
  </article>
</template>
