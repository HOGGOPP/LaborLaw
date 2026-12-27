<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { Calendar, Clock, RefreshRight } from '@element-plus/icons-vue'
import QaBadge from '../components/QaBadge.vue'
import QaOpinion from '../components/QaOpinion.vue'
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
const previews = reactive(new Map())
const sessionOptions = computed(() => sessions.value.map(item => ({
  item, preview: previews.get(item.sessionId)
})))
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
  previews.clear()
  sessions.value = available
  session.value = (active && available.find(item => item.sessionId === active.sessionId))
    || available.find(item => item.sessionId === selectedId)
    || available[0]
    || null
}

function questionSummary(question) {
  const chars = Array.from(question?.trim().replace(/\s+/g, ' ') || '')
  return chars.slice(0, 14).join('') + (chars.length > 14 ? '…' : '')
}

async function loadPreview({ sessionId, sessionToken }, firstPage) {
  const preview = reactive({})
  previews.set(sessionId, preview)
  const readOne = async pageNo => normalizeQaHistoryPage(
    await getQaSessionHistory(sessionId, sessionToken, { pageNo, pageSize: 1 })
  )
  try {
    // 历史按提问倒序返回。仅在首问不在本页时补查最后一条，不保存提问到浏览器存储。
    const latest = firstPage ?? await readOne(1)
    if (disposed || previews.get(sessionId) !== preview) return
    preview.status = latest.records[0]?.status
    const oldest = latest.pages > 1 ? await readOne(latest.total) : latest
    preview.summary = questionSummary(oldest.records.at(-1)?.question)
  } catch {
    // 摘要不可用时保留会话编号，只有选中会话的详情请求可以处理凭据失效。
  }
}

async function loadOtherPreviews(requestGenerationAtStart) {
  for (const item of sessions.value) {
    if (!isCurrent(requestGenerationAtStart)) return
    if (!isSameSession(item, session.value) && !previews.has(item.sessionId)) await loadPreview(item)
  }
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
    if (page.current === 1) loadPreview(capturedSession, page)
    else if (!previews.has(capturedSession.sessionId)) loadPreview(capturedSession)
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
    if (isCurrent(requestGenerationAtStart)) {
      loading.value = false
      loadOtherPreviews(requestGenerationAtStart)
    }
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
    <div class="page-heading">
      <div>
        <h2>问答历史</h2>
        <p>回看当前标签页保存的会话，核对每次回答的法律依据。</p>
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
        v-for="({ item, preview }, index) in sessionOptions"
        :key="item.sessionId"
        data-testid="qa-history-session"
        :type="isSameSession(session, item) ? 'primary' : 'default'"
        :aria-pressed="isSameSession(session, item)"
        @click="selectSession(item)"
      >
        <span>历史会话 {{ sessions.length - index }}</span>
        <QaBadge v-if="preview?.status" :status="preview.status" />
        <span v-if="preview?.summary" class="qa-session-summary">{{ preview.summary }}</span>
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
        <span>正在加载当前会话记录…</span>
      </div>

      <section v-else-if="!hasRows" class="panel qa-history-state">
        <el-empty description="当前会话还没有可展示的回答" data-testid="qa-history-empty">
          <p>返回智能咨询提出问题后，再到这里查看完整记录。</p>
          <el-button type="primary" @click="openConsult">继续咨询</el-button>
        </el-empty>
      </section>

      <div v-else class="qa-history-list">
        <QaOpinion
          v-for="item in rows"
          :key="item.answerId"
          history
          :result="item"
          :question="item.question"
          class="panel qa-history-item"
        >
          <div class="qa-history-times">
            <strong v-if="item.sequenceNo">第 {{ item.sequenceNo }} 问</strong>
            <span v-if="item.createdAt"><Calendar aria-hidden="true" />创建 {{ formatDateTime(item.createdAt) }}</span>
            <span v-if="item.completedAt"><Clock aria-hidden="true" />完成 {{ formatDateTime(item.completedAt) }}</span>
          </div>
        </QaOpinion>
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
