<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { Collection, Search } from '@element-plus/icons-vue'
import catalog from '../../../backend/src/main/resources/local-knowledge-manifest.json'

// 在线分片只提供索引元数据。原文与导入器使用同一清单，按部加载。
const editions = import.meta.glob('../../../request/data/*.json', { import: 'default' })
const selected = ref(catalog[0])
const articles = shallowRef([])
const loading = ref(false)
const failed = ref(false)
const query = ref('')
const keyword = computed(() => query.value.trim())
const page = ref(1)
const pageSize = 10
const reader = ref()
const matches = computed(() => articles.value.filter(article =>
  [article.title, article.content, article.id].some(value => value.includes(keyword.value))
))
const visible = computed(() => matches.value.slice((page.value - 1) * pageSize, page.value * pageSize))

watch(keyword, () => { page.value = 1 })
watch(selected, async (entry, _, onCleanup) => {
  let stale = false
  onCleanup(() => { stale = true })
  page.value = 1
  articles.value = []
  loading.value = true
  failed.value = false
  try {
    const data = await editions['../../../request/data/' + entry.file]()
    if (!stale) articles.value = data
  } catch {
    if (!stale) failed.value = true
  } finally {
    if (!stale) loading.value = false
  }
}, { immediate: true })

function segments(value) {
  return keyword.value ? value.split(keyword.value) : [value]
}

function goToPage(value) {
  page.value = value
  reader.value?.scrollIntoView?.({ block: 'start' })
}
</script>

<template>
  <div class="law-reader">
    <nav class="law-catalog panel" aria-label="法规目录">
      <h3><Collection aria-hidden="true" />法规目录 <small>{{ catalog.length }} 部</small></h3>
      <button v-for="entry in catalog" :key="entry.key" type="button"
              :aria-current="entry.key === selected.key ? 'true' : undefined"
              @click="selected = entry">{{ entry.title.replace(/^中华人民共和国/, '') }}</button>
    </nav>
    <section ref="reader" class="law-page panel" :aria-busy="loading">
      <h3>{{ selected.title }}</h3>
      <p>本地收录文本，适用前请核对官方现行版本。</p>
      <div class="reader-search">
        <el-input v-model="query" name="article-search" autocomplete="off" :prefix-icon="Search" clearable maxlength="100"
                  aria-label="在本部法规中检索" placeholder="输入条号或关键词…" />
        <span role="status">{{ keyword ? '匹配' : '共' }} {{ matches.length }} 条</span>
      </div>
      <p v-if="loading" role="status">正在加载条文…</p>
      <p v-else-if="failed" role="alert">条文加载失败，请刷新页面后重试。</p>
      <p v-else-if="!matches.length">本部法规中没有匹配的条文，试试其他关键词。</p>
      <article v-for="article in visible" :key="article.id" class="law-article">
        <h4>
          <template v-for="(part, i) in segments(article.title)" :key="i"><mark v-if="i">{{ keyword }}</mark>{{ part }}</template>
          <mark v-if="keyword && article.id.includes(keyword) && !article.title.includes(keyword)">{{ article.id }}</mark>
        </h4>
        <blockquote><template v-for="(part, i) in segments(article.content)" :key="i"><mark v-if="i">{{ keyword }}</mark>{{ part }}</template></blockquote>
      </article>
      <el-pagination v-if="matches.length > pageSize" background layout="prev, pager, next"
                     :pager-count="5" :current-page="page" :page-size="pageSize"
                     :total="matches.length" @current-change="goToPage" />
    </section>
  </div>
</template>
