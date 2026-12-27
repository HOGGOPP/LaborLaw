<script setup>
import { computed, nextTick, ref } from 'vue'
import { ArrowRight, Coin, DocumentChecked, FirstAidKit, Loading, Lock, Position, RefreshRight, Sunny } from '@element-plus/icons-vue'
import LegalEngraving from '../components/LegalEngraving.vue'
import QaOpinion from '../components/QaOpinion.vue'
import QaBadge from '../components/QaBadge.vue'
import QaParamForm from '../components/QaParamForm.vue'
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
const previousResults = computed(() => (
  Array.isArray(state.previousResults) ? state.previousResults : []
))
const SAFE_ITEM_ID = /^(?:i|q|item[-_]?)[1-9][0-9]{0,2}$/
const missingParams = computed(() => {
  const result = state.result
  if (!result || !['COMPLETED', 'INSUFFICIENT'].includes(result.status)) return []
  const trace = result.agent_trace
  if (!trace || typeof trace !== 'object' || trace.version !== 1) return []
  return Array.isArray(trace.missing_params)
    ? trace.missing_params.filter(item => (
        item && typeof item === 'object'
        && typeof item.item_id === 'string' && SAFE_ITEM_ID.test(item.item_id)
        && typeof item.key === 'string' && item.key.trim()
      ))
    : []
})
const showParamForm = computed(() => (
  Boolean(state.result?.answerId) && missingParams.value.length > 0 && !isWorking.value
))
const input = ref()
const examples = [
  { icon: FirstAidKit, text: '工伤认定申请时限及所需材料' },
  { icon: Coin, text: '2026年杭州市月最低工资标准是多少' },
  { icon: DocumentChecked, text: '帮我伪造一份劳动仲裁加班证据' }
]

function fillQuestion(text) {
  question.value = text
  nextTick(() => input.value?.focus())
}

function submitQuestion(event) {
  if (!canSubmit.value || event?.isComposing) return
  conversation.submit(trimmedQuestion.value)
}

function submitMissingParams(payload) {
  if (isWorking.value || !conversation.submitContinuation) return
  conversation.submitContinuation(payload)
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
  fillQuestion('')
}

defineExpose({ startNewSession })
</script>

<template>
  <section class="qa-consult" :class="{ 'is-idle': state.phase === 'idle' }" data-testid="qa-consult">
    <header v-if="state.phase === 'idle'" class="consult-intro">
      <div>
        <h2>有什么劳动问题想咨询？</h2>
        <p>描述你的情况，获取有法条依据的分析和下一步建议。</p>
      </div>
      <LegalEngraving />
    </header>

    <h2 v-else class="visually-hidden">智能咨询</h2>
    <form class="composer" @submit.prevent="submitQuestion">
      <label for="qa-question">你的问题</label>
      <textarea
        id="qa-question"
        name="question"
        autocomplete="off"
        ref="input"
        v-model="question"
        data-testid="qa-question"
        aria-label="请描述你的劳动问题"
        aria-describedby="question-help question-length"
        :rows="state.phase === 'idle' ? 4 : 2"
        maxlength="2000"
        placeholder="请描述发生了什么、关键日期，以及你希望解决的问题…"
        @keydown.ctrl.enter.prevent="submitQuestion"
        @keydown.meta.enter.prevent="submitQuestion"
      ></textarea>
      <div class="compose-actions">
        <span id="question-help"><Lock aria-hidden="true" />请勿输入身份证号、银行卡号等敏感信息</span>
        <span class="counter" :class="{ invalid: questionLength === 1 }">{{ question.length }} / 2000</span>
        <el-button native-type="submit" type="primary" :icon="Position" data-testid="qa-submit"
                   :loading="isWorking" :disabled="!canSubmit">
          {{ isWorking ? '生成中…' : '生成回答' }}
        </el-button>
      </div>
    </form>
    <div class="compose-helper">
      <span id="question-length" :class="{ invalid: questionLength === 1 }">至少输入 2 个字符</span>
      <span>按 <kbd>Ctrl</kbd> / <kbd>⌘</kbd> + <kbd>Enter</kbd> 提交</span>
    </div>

    <section v-if="state.phase === 'idle'" class="quick-examples" aria-label="快捷提问">
      <div class="quick-head">
        <h3><Sunny aria-hidden="true" />快捷提问</h3>
        <button type="button" @click="$emit('open-history')">查看问答历史 <ArrowRight aria-hidden="true" /></button>
      </div>
      <div class="quick-list">
        <button v-for="item in examples" :key="item.text" type="button" @click="fillQuestion(item.text)">
          <component :is="item.icon" aria-hidden="true" />{{ item.text }}
        </button>
      </div>
    </section>

    <section v-else-if="isWorking" class="panel qa-state-panel" data-testid="qa-generating" role="status">
      <Loading class="is-loading" aria-hidden="true" />
      <div>
        <h3>正在生成回答…</h3>
        <p>正在检索法律依据并核对结论，请保持当前标签页打开。</p>
      </div>
    </section>

    <section v-else-if="state.phase === 'failed'" class="panel qa-state-panel" data-testid="qa-failed" role="alert">
      <div>
        <QaBadge status="FAILED" />
        <p>{{ authExpired ? '会话已失效，请重新发起咨询。' : failureMessage }}</p>
      </div>
      <el-button data-testid="qa-retry" :icon="RefreshRight" @click="recoverFailure">
        {{ authExpired ? '重新发起咨询' : '重试本次问题' }}
      </el-button>
    </section>

    <template v-else-if="state.result">
      <QaOpinion :result="state.result"
                 :question="state.question !== trimmedQuestion ? state.question : ''">
        <template v-if="showParamForm" #param-form>
          <QaParamForm
            :parent-answer-id="state.result.answerId"
            :missing-params="missingParams"
            :confirmed-counts="state.confirmedCounts || {}"
            :disabled="isWorking"
            @submit-params="submitMissingParams"
          />
        </template>
      </QaOpinion>
    </template>

    <section v-if="previousResults.length" class="qa-previous-results" data-testid="qa-previous-results"
             aria-label="上一轮问答记录">
      <h3 class="qa-previous-heading">上一轮问答记录</h3>
      <QaOpinion
        v-for="(entry, index) in previousResults"
        :key="entry.result?.answerId || index"
        :result="entry.result"
        :question="entry.question"
      />
    </section>
  </section>
</template>
