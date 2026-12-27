<script setup>
import { ArrowDown } from '@element-plus/icons-vue'

defineProps({ trace: { type: Object, required: true } })
const stages = {
  EXTRACT: ['条款提取', '份文本', '条条款'],
  REVIEW: ['风险审查', '项候选', '项草稿'],
  AUDIT: ['证据质检', '项草稿', '项已核验']
}
</script>

<template>
  <details class="cr-disclosure cr-screen" data-testid="contract-trace" translate="no">
    <summary>查看 3-Agent 审查轨迹 <ArrowDown aria-hidden="true" /></summary>
    <ol class="cr-stages">
      <li v-for="step in trace.stages" :key="step.name">
        <div class="cr-line">
          <strong>{{ stages[step.name][0] }} <code>{{ step.name }}</code></strong>
          <span>{{ step.status }} · {{ step.elapsed }} ms</span>
        </div>
        <p>输入 {{ step.input }} {{ stages[step.name][1] }}，输出 {{ step.output }} {{ stages[step.name][2] }}</p>
        <p v-if="step.reason">原因码 <code>{{ step.reason }}</code></p>
      </li>
    </ol>
    <p>公开引用号 {{ trace.citationNos.map(no => '[' + no + ']').join(' ') || '无' }}</p>
  </details>
</template>
