<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { Calendar, Clock, DocumentCopy, RefreshRight } from '@element-plus/icons-vue'
import { getQaSessionHistory, normalizeQaHistoryPage } from '../api/qaHistory'
import {
  listQaSessions,
  removeQaSession,
  loadQaSession,
  QA_SESSIONS_CHANGED_EVENT
} from '../qa/sessionStore'

const emit = defineEmits(['open-consult'])

const sessions = ref(listQaSessions())
const session = ref(loadQaSession() || sessions.value[0] || null)
const rows = ref([])
const loading = ref(false)
const viewState = ref(session.value ? 'ready' : 'no-session')
const pagination = reactive({ pageNo: 1, pageSize: 10, total: 0, pages: 0 })

const hasRows = computed(() => rows.value.length > 0)
let requestGeneration = 0
let disposed = false

function isSameSession(first, second) {
  if (!first || !second) return first === second
  return first.sessionId === second.sessionId
    && first.sessionToken === second.sessionToken
}

function isCurrent(requestGenerationAtStart) {
  return !disposed && requestGenerationAtStart === requestGeneration
}

function syncSessions() {
  const available = listQaSessions()
  const selectedId = session.value?.sessionId
  const active = loadQaSession()
  sessions.value = available
  session.value = (active && available.find(item => item.sessionId === active.sessionId))
    || available.find(item => item.sessionId === selectedId)
    || available[0]
    || null
}

function handleSessionsChanged() {
  syncSessions()
  rows.value = []
  pagination.pageNo = 1
  pagination.total = 0
  loadHistory(1, pagination.pageSize)
}

function selectSession(value) {
  if (isSameSession(session.value, value)) return
  session.value = value
  rows.value = []
  pagination.pageNo = 1
  pagination.total = 0
  loadHistory(1, pagination.pageSize)
}

function errorStatus(error) {
  return error?.response?.status ?? error?.responseStatus
}

function statusLabel(status) {
  return ({
    COMPLETED: '已完成',
    GENERATING: '生成中',
    INSUFFICIENT: '依据不足',
    REFUSED: '无法回答',
    FAILED: '生成失败'
  })[status] || status || '未知状态'
}

function statusType(status) {
  return ({
    COMPLETED: 'success',
    GENERATING: 'warning',
    INSUFFICIENT: 'warning',
    REFUSED: 'info',
    FAILED: 'danger'
  })[status] || 'info'
}

function safeSourceUrl(value) {
  if (typeof value !== 'string' || !value.trim()) return null
  try {
    const url = new URL(value)
    return url.protocol === 'https:' || url.protocol === 'http:' ? url.href : null
  } catch {
    return null
  }
}

function formatDateTime(value) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hour12: false
  }).format(date)
}

async function loadHistory(pageNo = pagination.pageNo, pageSize = pagination.pageSize) {
  const requestGenerationAtStart = ++requestGeneration
  const capturedSession = session.value
  if (!capturedSession) {
    if (isCurrent(requestGenerationAtStart)) {
      rows.value = []
      loading.value = false
      viewState.value = 'no-session'
    }
    return
  }

  loading.value = true
  viewState.value = 'ready'
  try {
    const page = normalizeQaHistoryPage(await getQaSessionHistory(
      capturedSession.sessionId,
      capturedSession.sessionToken,
      { pageNo, pageSize }
    ))
    if (!isCurrent(requestGenerationAtStart)) return

    rows.value = page.records
    pagination.pageNo = page.current
    pagination.pageSize = page.size
    pagination.total = page.total
    pagination.pages = page.pages
  } catch (error) {
    if (!isCurrent(requestGenerationAtStart)) return

    const authFailure = errorStatus(error) === 401 || errorStatus(error) === 403

    rows.value = []
    pagination.total = 0
    if (authFailure) {
      removeQaSession(capturedSession.sessionId)
      if (!sessions.value.length) viewState.value = 'expired'
    } else {
      viewState.value = 'failed'
    }
  } finally {
    if (isCurrent(requestGenerationAtStart)) loading.value = false
  }
}

function retryHistory() {
  const previous = session.value
  syncSessions()
  const sessionChanged = !isSameSession(previous, session.value)
  return loadHistory(sessionChanged ? 1 : pagination.pageNo, pagination.pageSize)
}

function openConsult() {
  emit('open-consult')
}

onMounted(() => {
  window.addEventListener(QA_SESSIONS_CHANGED_EVENT, handleSessionsChanged)
  loadHistory()
})
onUnmounted(() => {
  disposed = true
  requestGeneration += 1
  window.removeEventListener(QA_SESSIONS_CHANGED_EVENT, handleSessionsChanged)
})
</script>

<template>
  <section class="page-template qa-history-page" data-testid="qa-history">
    <div class="qa-history-hero">
      <div class="hero-copy compact">
        <p class="eyebrow">SAVED SESSIONS</p>
        <h2>问答历史</h2>
        <p>这里展示当前标签页保存的历史会话。切换会话即可查看对应的回答、处理建议和法律来源。</p>
      </div>
      <el-button v-if="session" :icon="RefreshRight" :loading="loading" @click="retryHistory">
        刷新记录
      </el-button>
    </div>

    <nav
      v-if="sessions.length"
      class="qa-history-sessions"
      aria-label="历史会话"
    >
      <el-button
        v-for="(item, index) in sessions"
        :key="item.sessionId"
        data-testid="qa-history-session"
        :type="isSameSession(session, item) ? 'primary' : 'default'"
        :plain="!isSameSession(session, item)"
        @click="selectSession(item)"
      >
        历史会话 {{ sessions.length - index }}
      </el-button>
    </nav>

    <section v-if="viewState === 'no-session'" class="panel qa-history-state">
      <el-empty
        description="当前标签页还没有可读取的历史会话"
        data-testid="qa-history-empty"
      >
        <p>先到智能咨询提出一个具体问题。新建会话后，已完成的回答仍会保留在这里。</p>
        <div class="qa-history-empty-actions">
          <el-button
            data-testid="qa-history-discover"
            :icon="RefreshRight"
            @click="retryHistory"
          >
            检查已有会话
          </el-button>
          <el-button type="primary" @click="openConsult">发起智能咨询</el-button>
        </div>
      </el-empty>
    </section>

    <section
      v-else-if="viewState === 'expired'"
      class="panel qa-history-state"
      data-testid="qa-history-expired"
      role="alert"
    >
      <el-empty description="当前会话已失效，请重新发起咨询">
        <p>出于隐私保护，失效会话不会继续读取。新的咨询会创建新的当前会话。</p>
        <el-button type="primary" @click="openConsult">重新发起咨询</el-button>
      </el-empty>
    </section>

    <section
      v-else-if="viewState === 'failed'"
      class="panel qa-history-state"
      data-testid="qa-history-failed"
      role="alert"
    >
      <el-empty description="历史记录加载失败">
        <p>请检查服务连接后重试。当前会话仍保留在这个标签页中。</p>
        <el-button :icon="RefreshRight" type="primary" @click="retryHistory">重新加载</el-button>
      </el-empty>
    </section>

    <template v-else>
      <div v-if="loading && !hasRows" class="panel qa-history-loading" aria-live="polite">
        <el-skeleton :rows="5" animated />
        <span>正在加载当前会话记录</span>
      </div>

      <section v-else-if="!hasRows" class="panel qa-history-state">
        <el-empty description="当前会话还没有可展示的回答" data-testid="qa-history-empty">
          <p>返回智能咨询提出问题后，再到这里查看完整记录。</p>
          <el-button type="primary" @click="openConsult">继续咨询</el-button>
        </el-empty>
      </section>

      <div v-else class="qa-history-list">
        <article
          v-for="item in rows"
          :key="item.answerId"
          class="panel qa-history-item"
          data-testid="qa-history-item"
        >
          <header class="qa-history-item-head">
            <div>
              <p class="qa-history-sequence">会话记录 {{ String(item.sequenceNo || 1).padStart(2, '0') }}</p>
              <h3>{{ item.question }}</h3>
            </div>
            <el-tag :type="statusType(item.status)" effect="plain">
              {{ statusLabel(item.status) }}
            </el-tag>
          </header>

          <div class="qa-history-times">
            <span><Calendar aria-hidden="true" />创建 {{ formatDateTime(item.createdAt) }}</span>
            <span><Clock aria-hidden="true" />完成 {{ formatDateTime(item.completedAt) }}</span>
          </div>

          <div v-if="item.answer" class="qa-history-answer">
            <section v-if="item.answer.conclusionSummary">
              <h4>结论摘要</h4>
              <p>{{ item.answer.conclusionSummary }}</p>
            </section>
            <section v-if="item.answer.actionSteps?.length">
              <h4>下一步怎么做</h4>
              <ol>
                <li v-for="step in item.answer.actionSteps" :key="step">{{ step }}</li>
              </ol>
            </section>
            <section v-if="item.answer.evidenceChecklist?.length">
              <h4>建议准备的证据</h4>
              <ul class="qa-chip-list">
                <li v-for="evidence in item.answer.evidenceChecklist" :key="evidence">
                  <DocumentCopy aria-hidden="true" />
                  <span>{{ evidence }}</span>
                </li>
              </ul>
            </section>
            <section v-if="item.answer.cautions?.length" class="qa-cautions">
              <h4>注意事项</h4>
              <ul>
                <li v-for="caution in item.answer.cautions" :key="caution">{{ caution }}</li>
              </ul>
            </section>
            <p v-if="item.answer.disclaimer" class="qa-disclaimer">{{ item.answer.disclaimer }}</p>
          </div>

          <section v-if="item.citations?.length" class="qa-history-citations" aria-label="回答引用">
            <h4>法律依据</h4>
            <article
              v-for="citation in item.citations"
              :key="citation.citationNo"
              class="qa-citation"
              data-testid="qa-history-citation"
            >
              <div class="qa-citation-number" aria-hidden="true">
                {{ String(citation.citationNo).padStart(2, '0') }}
              </div>
              <div class="qa-citation-body">
                <div class="qa-citation-heading">
                  <h4>{{ citation.sourceTitle || '法律依据' }}</h4>
                  <span v-if="citation.articleNo">{{ citation.articleNo }}</span>
                </div>
                <p v-if="citation.section" class="qa-citation-section">{{ citation.section }}</p>
                <blockquote v-if="citation.quote">{{ citation.quote }}</blockquote>
                <a
                  v-if="safeSourceUrl(citation.sourceUrl)"
                  :href="safeSourceUrl(citation.sourceUrl)"
                  target="_blank"
                  rel="noopener noreferrer"
                >查看来源</a>
              </div>
            </article>
          </section>
        </article>
      </div>

      <el-pagination
        v-if="pagination.total > pagination.pageSize"
        v-model:current-page="pagination.pageNo"
        v-model:page-size="pagination.pageSize"
        class="qa-history-pagination"
        :page-sizes="[10, 20, 50]"
        :pager-count="5"
        :total="pagination.total"
        layout="total, sizes, prev, pager, next"
        background
        @current-change="pageNo => loadHistory(pageNo, pagination.pageSize)"
        @size-change="pageSize => loadHistory(1, pageSize)"
      />
    </template>
  </section>
</template>
