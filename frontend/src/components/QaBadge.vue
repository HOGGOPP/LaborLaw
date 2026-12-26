<script setup>
defineProps({ status: String, hasCitations: Boolean })
const labels = {
  GENERATING: '生成中',
  INSUFFICIENT: '依据不足 · 已拦截',
  REFUSED: '安全拒答',
  FAILED: '服务异常',
  COMPLETED: '已完成'
}
</script>

<template>
  <span class="qa-badge" :data-status="status">
    {{ status === 'COMPLETED' && hasCitations ? '已完成 · 已核验依据' : (labels[status] || '未知状态') }}
  </span>
</template>
