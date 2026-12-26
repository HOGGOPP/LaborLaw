<script setup>
import { computed, ref } from 'vue'
import { ArrowRight, Clock, DocumentCopy, RefreshRight } from '@element-plus/icons-vue'
import { useQaConversation } from '../qa/useQaConversation'

defineEmits(['open-history'])

const conversation = useQaConversation()
const question = ref('')

const state = conversation.state
const failureMessage = computed(() => {
  switch (state.result?.diagnosticCode) {
    case 'CHAT_UNAVAILABLE': return '大模型服务暂不可用，请稍后重试。'
    case 'CHAT_RATE_LIMITED': return '大模型请求已限流，请稍后再试。'
    case 'CHAT_TIMEOUT': return '大模型响应超时，请稍后重试。'
    case 'RETRIEVAL_EMBEDDING_UNAVAILABLE':
    case 'RETRIEVAL_SEARCH_UNAVAILABLE': return '知识库检索服务暂不可用，请稍后重试。'
    default: return '回答生成失败。'
  }
})
const trimmedQuestion = computed(() => question.value.trim())
const isWorking = computed(() => state.phase === 'submitting' || state.phase === 'generating')
const questionLength = computed(() => trimmedQuestion.value.length)
const canSubmit = computed(() => (
  questionLength.value >= 2
  && questionLength.value <= 2000
  && !isWorking.value
))
const authExpired = computed(() => [401, 403].includes(
  state.error?.response?.status ?? state.error?.responseStatus
))
const statusLabel = computed(() => ({
  completed: '回答已完成',
  insufficient: '依据不足',
  refused: '无法回答',
  failed: '生成失败'
})[state.phase] || '等待提问')

function safeSourceUrl(value) {
  if (typeof value !== 'string' || !value.trim()) return null
  try {
    const url = new URL(value)
    return url.protocol === 'https:' || url.protocol === 'http:' ? url.href : null
  } catch {
    return null
  }
}

function submitQuestion() {
  if (!canSubmit.value) return
  conversation.submit(trimmedQuestion.value)
}

function recoverFailure() {
  if (!authExpired.value) {
    conversation.retry()
    return
  }
  const retainedQuestion = trimmedQuestion.value
  conversation.newSession()
  if (retainedQuestion.length >= 2 && retainedQuestion.length <= 2000) {
    conversation.submit(retainedQuestion)
  }
}

function startNewSession() {
  conversation.newSession()
  question.value = ''
}
</script>

<template>
  <section class="qa-consult" data-testid="qa-consult">
    <section class="panel qa-question-panel">
      <div class="qa-question-copy">
        <p class="eyebrow">智能咨询</p>
        <h3>把一个具体劳动问题讲清楚</h3>
        <p>说明发生了什么、关键日期和你希望解决的事。请勿填写身份证号、银行卡号等敏感信息。</p>
      </div>

      <el-input
        v-model="question"
        data-testid="qa-question"
        aria-label="请描述你的劳动问题"
        type="textarea"
        :rows="5"
        resize="vertical"
        maxlength="2000"
        show-word-limit
        placeholder="例如：我入职两个月仍未签书面劳动合同，工资每月 6000 元，可以主张什么权利？"
        @keydown.ctrl.enter.prevent="submitQuestion"
        @keydown.meta.enter.prevent="submitQuestion"
      />

      <div class="qa-question-actions">
        <span class="qa-input-hint">输入 2–2000 个字符，Ctrl / ⌘ + Enter 生成回答</span>
        <div class="qa-action-buttons">
          <el-button
            data-testid="qa-new-session"
            :icon="RefreshRight"
            @click="startNewSession"
          >
            新会话
          </el-button>
          <el-button
            data-testid="qa-submit"
            type="primary"
            :loading="isWorking"
            :disabled="!canSubmit"
            @click="submitQuestion"
          >
            生成回答
          </el-button>
        </div>
      </div>
    </section>

    <section
      v-if="isWorking"
      class="panel qa-state-panel qa-state-working"
      data-testid="qa-generating"
      aria-live="polite"
    >
      <div class="qa-pulse" aria-hidden="true"></div>
      <div>
        <h3>正在生成回答</h3>
        <p>系统正在核对法律依据并整理可执行的下一步，请保持当前标签页打开。</p>
      </div>
    </section>

    <section
      v-if="state.phase === 'insufficient'"
      class="panel qa-state-panel"
      data-testid="qa-insufficient"
      role="status"
    >
      <strong>现有法律依据不足，暂时无法形成可靠回答。</strong>
      <span>请补充劳动关系、关键时间、所在地区或已有证据后重新提问。</span>
    </section>

    <section
      v-if="state.phase === 'refused'"
      class="panel qa-state-panel"
      data-testid="qa-refused"
      role="status"
    >
      <strong>这个问题超出劳动合同法律咨询范围。</strong>
      <span>请换成与入职、工资、工时、社保、解除或劳动仲裁有关的具体问题。</span>
    </section>

    <section
      v-if="state.phase === 'failed'"
      class="panel qa-state-panel qa-state-failed"
      data-testid="qa-failed"
      role="alert"
    >
      <div>
        <strong>{{ failureMessage }}</strong>
        <span v-if="authExpired">会话已失效，请重新发起咨询。</span>
      </div>
      <el-button data-testid="qa-retry" :icon="RefreshRight" @click="recoverFailure">{{ authExpired ? '重新发起咨询' : '重试本次问题' }}</el-button>
    </section>

    <section
      v-if="state.result?.answer && state.phase !== 'failed'"
      class="qa-result-grid"
      data-testid="qa-answer"
    >
      <article class="panel qa-answer-panel">
        <header class="qa-result-head">
          <div>
            <p class="eyebrow">结构化回答</p>
            <h3>针对当前问题的处理建议</h3>
          </div>
          <el-tag
            :type="state.phase === 'completed' ? 'success' : state.phase === 'failed' ? 'danger' : 'warning'"
            effect="plain"
          >
            {{ statusLabel }}
          </el-tag>
        </header>

        <div v-if="state.result.answer.conclusionSummary" class="qa-answer-section qa-conclusion">
          <h4>结论摘要</h4>
          <p>{{ state.result.answer.conclusionSummary }}</p>
        </div>

        <div v-if="state.result.answer.actionSteps?.length" class="qa-answer-section">
          <h4>下一步怎么做</h4>
          <ol class="qa-numbered-list">
            <li v-for="item in state.result.answer.actionSteps" :key="item">{{ item }}</li>
          </ol>
        </div>

        <div
          v-if="state.result.answer.evidenceChecklist?.length"
          class="qa-answer-section"
        >
          <h4>建议准备的证据</h4>
          <ul class="qa-chip-list">
            <li v-for="item in state.result.answer.evidenceChecklist" :key="item">
              <DocumentCopy aria-hidden="true" />
              <span>{{ item }}</span>
            </li>
          </ul>
        </div>

        <div v-if="state.result.answer.cautions?.length" class="qa-answer-section qa-cautions">
          <h4>注意事项</h4>
          <ul>
            <li v-for="item in state.result.answer.cautions" :key="item">{{ item }}</li>
          </ul>
        </div>

        <p v-if="state.result.answer.disclaimer" class="qa-disclaimer">
          {{ state.result.answer.disclaimer }}
        </p>
      </article>

      <aside class="panel qa-citations-panel" aria-label="法律依据">
        <header class="qa-result-head">
          <div>
            <p class="eyebrow">引用溯源</p>
            <h3>法律依据</h3>
          </div>
          <span class="qa-citation-count">{{ state.result.citations?.length || 0 }} 条</span>
        </header>

        <article
          v-for="citation in state.result.citations || []"
          :key="citation.citationNo"
          class="qa-citation"
          data-testid="qa-citation"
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
            >
              查看来源 <ArrowRight aria-hidden="true" />
            </a>
          </div>
        </article>

        <el-empty
          v-if="!(state.result.citations?.length)"
          :image-size="64"
          description="本次回答没有可展示的引用来源"
        />
      </aside>
    </section>

    <section v-if="state.phase === 'idle'" class="qa-idle-guidance" aria-label="咨询说明">
      <Clock aria-hidden="true" />
      <p>回答会区分结论、下一步、证据和注意事项；只有后端实际返回的法律来源才会显示在引用区。</p>
      <el-button link type="primary" @click="$emit('open-history')">查看当前会话历史</el-button>
    </section>
  </section>
</template>
