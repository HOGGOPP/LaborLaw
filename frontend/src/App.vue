<script setup>
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref } from 'vue'
import {
  ChatDotRound,
  Collection,
  DocumentChecked,
  FolderOpened,
  Clock,
  Fold,
  Expand,
  Refresh,
  Lock,
  Warning
} from '@element-plus/icons-vue'
import { getHealthStatus } from './api/http'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import QaConsultView from './views/QaConsultView.vue'
import QaHistoryView from './views/QaHistoryView.vue'

const KnowledgeDocsView = defineAsyncComponent(() => import('./views/KnowledgeDocsView.vue'))
const KnowledgeSourcesView = defineAsyncComponent(() => import('./views/KnowledgeSourcesView.vue'))

const activeView = ref('consult')
const collapsed = ref(false)
const consult = ref()
const workspace = ref()
const health = ref({ status: 'checking', text: '正在检查服务…' })
const reviewText = ref('合同约定：乙方试用期为六个月，试用期工资为正式工资的70%。甲方可根据经营需要随时解除劳动合同。')

const showDemoModules = import.meta.env.VITE_SHOW_DEMO_MODULES === 'true'
const navItems = [
  { key: 'consult', label: '智能咨询', icon: ChatDotRound },
  { key: 'review', label: '合同审查', icon: DocumentChecked, preview: true },
  { key: 'sources', label: '法律依据库', icon: Collection },
  { key: 'history', label: '问答历史', icon: Clock },
  { key: 'feedback', label: '反馈处理', icon: Warning, preview: true },
  { key: 'admin', label: '知识库管理', icon: FolderOpened }
].filter(item => showDemoModules || !item.preview)

const currentPage = computed(() => navItems.find(item => item.key === activeView.value))

async function checkBackend() {
  health.value = { status: 'checking', text: '正在检查服务…' }
  try {
    const data = await getHealthStatus()
    health.value = data?.status === 'ok'
      ? { status: 'ok', text: '服务已连接' }
      : { status: 'error', text: '服务状态异常' }
  } catch (error) {
    health.value = { status: 'error', text: '服务未连接' }
  }
}

function syncPage() {
  const item = navItems.find(item => '#/' + item.key === location.hash)
  activeView.value = item?.key || 'consult'
  document.documentElement.scrollTop = 0
}

function navigate(key) {
  location.hash = '/' + key
}

onMounted(() => {
  syncPage()
  window.addEventListener('hashchange', syncPage)
  checkBackend()
})
onUnmounted(() => window.removeEventListener('hashchange', syncPage))
</script>

<template>
  <el-config-provider :locale="zhCn">
  <a href="#workspace" class="skip-link" @click.prevent="workspace.focus()">跳到工作区</a>
  <div class="app-shell" :class="{ collapsed }">
    <aside class="side-nav">
      <div class="brand">
        <svg viewBox="0 0 44 44" width="42" height="42" aria-hidden="true" fill="none"
             stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M22 4v28M7 12l15-4 15 4M10 12l-6 12h12l-6-12ZM34 12l-6 12h12l-6-12Z"/>
          <path d="M4 24q6 9 12 0M28 24q6 9 12 0M5 33q10-2 17 4 7-6 17-4M5 37q10-2 17 4 7-6 17-4"/>
          <circle cx="22" cy="8" r="2" fill="currentColor"/>
        </svg>
        <div class="brand-copy" translate="no">
          <h1>劳动合同法律助手</h1>
          <p lang="en">Labor Law Desk</p>
        </div>
      </div>
      <nav class="nav-list" aria-label="主导航">
        <p class="nav-caption">工作空间</p>
        <a
          v-for="item in navItems"
          :key="item.key"
          class="nav-item"
          :href="'#/' + item.key"
          :aria-current="activeView === item.key ? 'page' : undefined"
          :title="item.label"
        >
          <el-icon aria-hidden="true"><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </a>
      </nav>
      <div class="side-note">
        <strong><Lock aria-hidden="true" /> 咨询声明</strong>
        <p>本系统提供法律信息检索与咨询辅助，不构成正式法律意见。</p>
      </div>
    </aside>

    <main class="workspace" ref="workspace" id="workspace" tabindex="-1">
      <header class="topbar">
        <div class="breadcrumb">
          <button type="button" class="icon-button nav-toggle" :aria-expanded="!collapsed"
                  :aria-label="collapsed ? '展开导航' : '收起导航'" @click="collapsed = !collapsed">
            <Expand v-if="collapsed" aria-hidden="true" /><Fold v-else aria-hidden="true" />
          </button>
          <span>工作台</span><span aria-hidden="true">/</span>
          <strong>{{ currentPage?.label }}</strong>
        </div>
        <div class="status-cluster">
          <span role="status" class="health" :data-state="health.status">{{ health.text }}</span>
          <button type="button" class="icon-button" aria-label="重新检查服务" title="重新检查服务"
                  :disabled="health.status === 'checking'" @click="checkBackend">
            <Refresh aria-hidden="true" :class="{ 'is-loading': health.status === 'checking' }" />
          </button>
        </div>
        <el-button v-if="activeView === 'consult'" class="new-session" data-testid="qa-new-session"
                   @click="consult.startNewSession()">
          <span aria-hidden="true">＋</span> 新会话
        </el-button>
      </header>

      <QaConsultView
        ref="consult"
        v-show="activeView === 'consult'"
        @open-history="navigate('history')"
      />

      <section v-if="showDemoModules && activeView === 'review'" class="split-view">
        <section class="panel">
          <p class="eyebrow">合同条款审查</p>
          <h3>粘贴条款，辅助识别明显风险点</h3>
          <el-input v-model="reviewText" type="textarea" :rows="12" resize="none" />
        </section>
        <section class="panel review-result">
          <div
            class="review-demo-notice"
            data-testid="contract-review-demo"
            role="status"
          >
            <strong>静态演示</strong><span>未连接合同审查后端</span>
          </div>
          <p class="eyebrow">静态演示结果</p>
          <h3>总体风险等级：中高</h3>
          <div class="risk-card">
            <el-tag type="danger">试用期风险</el-tag>
            <p>六个月试用期需要结合劳动合同期限判断是否合法，试用期工资比例也应核对最低工资和约定工资要求。</p>
          </div>
          <div class="risk-card">
            <el-tag type="warning">解除条款风险</el-tag>
            <p>“随时解除劳动合同”表述过宽，建议改为符合法定解除条件的具体场景。</p>
          </div>
        </section>
      </section>

      <KnowledgeSourcesView v-else-if="activeView === 'sources'" />

      <QaHistoryView v-else-if="activeView === 'history'" @open-consult="navigate('consult')" />

      <KnowledgeDocsView v-else-if="activeView === 'admin'" />

      <section v-else-if="showDemoModules && activeView === 'feedback'" class="panel placeholder-panel">
        <p class="eyebrow">模块预览</p>
        <h3>{{ navItems.find((item) => item.key === activeView)?.label }}</h3>
        <p>该模块已预留入口，后续接入真实接口后可继续扩展，不影响当前前后端健康检查和演示链路。</p>
      </section>
    </main>
  </div>
  </el-config-provider>
</template>
