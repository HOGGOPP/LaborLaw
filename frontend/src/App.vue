<script setup>
import { computed, onMounted, ref } from 'vue'
import {
  ChatDotRound,
  Collection,
  DocumentChecked,
  FolderOpened,
  Memo,
  Monitor,
  Warning
} from '@element-plus/icons-vue'
import { getHealthStatus } from './api/http'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import KnowledgeDocsView from './views/KnowledgeDocsView.vue'
import KnowledgeSourcesView from './views/KnowledgeSourcesView.vue'
import QaConsultView from './views/QaConsultView.vue'
import QaHistoryView from './views/QaHistoryView.vue'

const activeView = ref('consult')
const health = ref({ status: 'checking', text: '正在检查后端服务' })
const reviewText = ref('合同约定：乙方试用期为六个月，试用期工资为正式工资的70%。甲方可根据经营需要随时解除劳动合同。')

const showDemoModules = import.meta.env.VITE_SHOW_DEMO_MODULES === 'true'
const navItems = [
  { key: 'consult', label: '智能咨询', icon: ChatDotRound },
  { key: 'review', label: '合同审查', icon: DocumentChecked, preview: true },
  { key: 'sources', label: '法律依据库', icon: Collection },
  { key: 'history', label: '问答历史', icon: Memo },
  { key: 'feedback', label: '反馈处理', icon: Warning, preview: true },
  { key: 'admin', label: '知识库管理', icon: FolderOpened }
].filter(item => showDemoModules || !item.preview)

const healthType = computed(() => {
  if (health.value.status === 'ok') return 'success'
  if (health.value.status === 'checking') return 'warning'
  return 'danger'
})

async function checkBackend() {
  health.value = { status: 'checking', text: '正在检查后端服务' }
  try {
    const data = await getHealthStatus()
    health.value = data?.status === 'ok'
      ? { status: 'ok', text: '后端服务已连接' }
      : { status: 'error', text: '后端状态异常' }
  } catch (error) {
    health.value = { status: 'error', text: '后端服务未连接' }
  }
}

onMounted(checkBackend)
</script>

<template>
  <el-config-provider :locale="zhCn">
  <div class="app-shell">
    <aside class="side-nav">
      <div class="brand">
        <div class="brand-mark">法</div>
        <div>
          <h1>劳动合同法律助手</h1>
          <p>RAG Legal Desk</p>
        </div>
      </div>

      <nav class="nav-list" aria-label="主导航">
        <button
          v-for="item in navItems"
          :key="item.key"
          class="nav-item"
          :class="{ active: activeView === item.key }"
          type="button"
          @click="activeView = item.key"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </button>
      </nav>

      <div class="side-note">
        <strong>咨询边界</strong>
        <p>本系统提供法律信息检索与咨询辅助，不构成正式法律意见。</p>
      </div>
    </aside>

    <main class="workspace">
      <header class="topbar">
        <div>
          <p class="eyebrow">法律依据可追溯 · 维权路径可执行</p>
          <h2>劳动合同智能咨询工作台</h2>
        </div>
        <div class="status-cluster">
          <el-tag :type="healthType" effect="light">{{ health.text }}</el-tag>
          <el-button :icon="Monitor" @click="checkBackend">重新检查</el-button>
        </div>
      </header>

      <QaConsultView
        v-show="activeView === 'consult'"
        @open-history="activeView = 'history'"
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

      <QaHistoryView v-else-if="activeView === 'history'" @open-consult="activeView = 'consult'" />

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
