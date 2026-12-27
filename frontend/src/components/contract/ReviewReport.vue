<script setup>
import { ref, useId } from 'vue'
import { ArrowDown, Download, Printer } from '@element-plus/icons-vue'
import { downloadMarkdown } from '../../contract/export'
import ReviewCitation from './ReviewCitation.vue'
import ReviewTrace from './ReviewTrace.vue'

const props = defineProps({ report: { type: Object, required: true } })
const id = useId()
const exportError = ref('')
const expanded = ref(false)

function exportReport(print) {
  exportError.value = ''
  try {
    if (print) window.print()
    else downloadMarkdown(props.report)
  } catch {
    exportError.value = print ? '无法打开打印窗口，请检查浏览器设置。' : '无法下载报告，请检查浏览器设置。'
  }
}
</script>

<template>
  <article class="panel cr-report" data-testid="contract-report" aria-label="劳动合同审查报告">
    <header class="cr-line">
      <h3>劳动合同审查报告</h3>
      <div class="cr-actions cr-screen">
        <button type="button" @click="exportReport(false)"><Download aria-hidden="true" />下载 Markdown</button>
        <button type="button" @click="exportReport(true)"><Printer aria-hidden="true" />打印 PDF</button>
      </div>
    </header>
    <p v-if="exportError" role="alert" class="cr-error cr-screen">{{ exportError }}</p>
    <div class="cr-overview">
      <div class="cr-line">
        <div class="cr-badges" role="status">
          <strong v-for="badge in report.badges" :key="badge.code" class="cr-badge"
                  :data-level="badge.code">{{ badge.label }}</strong>
        </div>
        <span>{{ report.scope }} · 审查基准日 {{ report.date }}</span>
      </div>
      <p>{{ report.summary }}</p>
    </div>

    <section v-for="group in report.groups" :key="group.title" class="cr-group">
      <h4>{{ group.title }} <span>{{ group.items.length }} 项</span></h4>
      <article v-for="(item, i) in group.items" :key="i" class="cr-item" :data-level="item.level">
        <h5><span class="cr-badge" :data-level="item.level">{{ item.label }}</span>{{ item.title }}</h5>
        <p>{{ item.reason }}</p>
        <p class="cr-suggestion"><strong>建议</strong>{{ item.suggestion }}</p>
        <p v-if="item.reasonCode" class="cr-meta">原因码 <code>{{ item.reasonCode }}</code></p>
        <ReviewCitation v-for="citation in item.citations" :key="citation.no" :citation="citation" />
      </article>
    </section>
    <section v-if="report.clauses.length" class="cr-disclosure">
      <button type="button" :aria-controls="id" :aria-expanded="expanded" @click="expanded = !expanded">
        查看脱敏条款（{{ report.clauses.length }}）<ArrowDown aria-hidden="true" />
      </button>
      <h4 class="cr-print">脱敏条款</h4>
      <ol v-show="expanded" :id="id" class="cr-clauses">
        <li v-for="(clause, index) in report.clauses" :key="index">
          <strong>第 {{ clause.paragraph }} 段 · {{ clause.title }}</strong>
          <p>{{ clause.excerpt }}</p>
        </li>
      </ol>
    </section>
    <ReviewTrace v-if="report.trace" :trace="report.trace" />
    <footer>{{ report.disclaimer }}</footer>
  </article>
</template>
