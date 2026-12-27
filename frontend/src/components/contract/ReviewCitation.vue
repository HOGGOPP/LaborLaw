<script setup>
import { ref, useId } from 'vue'
import { ArrowDown, Collection } from '@element-plus/icons-vue'

defineProps({ citation: { type: Object, required: true } })
const expanded = ref(false)
const id = useId()
</script>

<template>
  <div class="cr-source">
    <button type="button" class="cr-chip" :aria-expanded="expanded" :aria-controls="id" @click="expanded = !expanded">
      <Collection aria-hidden="true" />
      <span>[{{ citation.no }}] {{ citation.label }}</span>
      <ArrowDown aria-hidden="true" />
    </button>
    <div v-show="expanded" class="cr-quote" :id="id">
      <strong>[{{ citation.no }}] {{ citation.source }} {{ citation.location }}</strong>
      <p class="cr-meta">版本 ID {{ citation.version }} · {{ citation.date }} 生效</p>
      <blockquote>{{ citation.quote }}</blockquote>
    </div>
  </div>
</template>
