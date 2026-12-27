<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, useId } from 'vue'
import {
  ArrowRight, Collection, Delete, Document, DocumentChecked, FolderOpened, Loading, Lock, Search
} from '@element-plus/icons-vue'
import { reviewContract, ContractReviewError } from '../api/contractReview'
import { readContractFile, textProblem, TEXT_LIMIT } from '../contract/input'
import { presentReport } from '../contract/report'
import ReviewReport from '../components/contract/ReviewReport.vue'
import '../styles/contract-review.css'

// 由入口在功能开启时挂载。样例只提供 { label, text }，范围始终由用户选择。
defineProps({ samples: { type: Array, default: () => [] } })

const id = useId()
const editor = ref()
const picker = ref()
const result = ref()
const text = ref('')
const scope = ref('EXCERPT')
const report = shallowRef(null)
const error = ref('')
const reading = shallowRef(null)
const dragging = ref(false)
const request = shallowRef(null)
const busy = computed(() => !!reading.value || !!request.value)
const length = computed(() => Array.from(text.value).length)
const problem = computed(() => textProblem(text.value, length.value))
const canReview = computed(() => !busy.value && !problem.value)

function invalidate() {
  report.value = null
  error.value = ''
}

function fill(value) {
  invalidate()
  text.value = value
  nextTick(() => editor.value?.focus())
}

function clear() {
  reading.value = null
  request.value?.abort()
  request.value = null
  invalidate()
  text.value = ''
  scope.value = 'EXCERPT'
  dragging.value = false
}

async function preview(files) {
  dragging.value = false
  if (busy.value || !files?.length) return
  const pending = readContractFile(files)
  reading.value = pending
  error.value = ''
  const file = await pending
  if (reading.value !== pending) return
  reading.value = null
  if (file.error) error.value = file.error + (text.value ? ' 已保留原输入。' : '')
  else fill(file.text)
}

function selectFile(event) {
  preview(event.target.files)
  event.target.value = ''
}

async function submit() {
  if (!canReview.value) return
  invalidate()
  const controller = new AbortController()
  request.value = controller
  try {
    const data = await reviewContract({ text: text.value, scope: scope.value }, controller.signal)
    if (controller.signal.aborted) return
    report.value = presentReport(data, scope.value)
    await nextTick()
    result.value?.focus()
  } catch (failure) {
    if (!controller.signal.aborted) {
      error.value = failure instanceof ContractReviewError
        ? failure.message : '未能生成审查报告，请稍后重试。'
    }
  } finally {
    if (request.value === controller) request.value = null
  }
}

onMounted(() => window.addEventListener('pagehide', clear))
onBeforeUnmount(() => {
  window.removeEventListener('pagehide', clear)
  clear()
})
</script>

<template>
  <section class="page-template contract-review" data-testid="contract-review">
    <header class="page-heading cr-screen">
      <h2>劳动合同审查</h2>
      <p><Lock aria-hidden="true" />本页不保存合同，刷新后清空</p>
    </header>
    <div class="cr-layout">
      <section class="panel cr-input cr-screen" aria-label="合同输入">
        <div class="cr-line">
          <h3><label :for="id">合同文本</label></h3>
          <button type="button" class="cr-clear" :disabled="!busy && !text && !error" @click="clear">
            <Delete aria-hidden="true" />{{ busy ? '取消并清空' : '清空' }}
          </button>
        </div>
        <div class="cr-scope" role="radiogroup" aria-label="审查范围" :aria-describedby="id + '-scope'">
          <label v-for="option in ['EXCERPT', 'FULL']" :key="option">
            <input v-model="scope" type="radio" :name="id + '-scope'" :value="option"
                   :disabled="busy" @change="invalidate" />
            {{ option === 'FULL' ? '完整合同' : '合同片段' }}
          </label>
        </div>
        <p :id="id + '-scope'" class="cr-meta">
          {{ scope === 'FULL' ? '请提供完整合同，以便核查是否缺少必备条款。' : '仅审查所选片段，不判断整份合同是否缺少条款。' }}
        </p>
        <div class="cr-editor" :class="{ 'is-dragging': dragging }"
             @dragover.prevent="dragging = !busy" @dragleave.self="dragging = false"
             @drop.prevent="preview($event.dataTransfer?.files)">
          <textarea :id="id" ref="editor" v-model="text" :readonly="busy" rows="9" autocomplete="off"
                    spellcheck="false" data-testid="contract-text"
                    :aria-invalid="!!text && !!problem" :aria-describedby="id + '-length'"
                    placeholder="在这里粘贴劳动合同，或拖入 TXT / MD 文件。建议先移除姓名、证件号等个人信息。"
                    @input="invalidate" />
          <div class="cr-line">
            <input ref="picker" type="file" accept=".txt,.md" hidden :disabled="busy" @change="selectFile" />
            <button type="button" :disabled="busy" @click="picker.click()">
              <FolderOpened aria-hidden="true" />{{ reading ? '读取中…' : '选择文件' }}
            </button>
            <span :id="id + '-length'" :class="{ 'cr-error': length > TEXT_LIMIT }">
              {{ length.toLocaleString('zh-CN') }} / 20,000 字符
            </span>
          </div>
        </div>
        <p class="cr-meta">可拖入 UTF-8 编码的 TXT / MD 文件，最大 128 KiB。</p>
        <div v-if="samples.length" class="cr-samples">
          <span>试用样例</span>
          <button v-for="sample in samples" :key="sample.label" type="button" :disabled="busy"
                  @click="fill(sample.text)">{{ sample.label }}</button>
        </div>
        <p v-if="error || (text && problem)" class="cr-error" role="alert">{{ error || problem }}</p>
        <button type="button" class="cr-submit" data-testid="contract-submit" :disabled="!canReview" @click="submit">
          <template v-if="request"><Loading class="cr-spin" aria-hidden="true" />审查中…</template>
          <template v-else>开始审查 <ArrowRight aria-hidden="true" /></template>
        </button>
        <p class="cr-meta cr-policy">文件在本地预览，点击「开始审查」才提交文本。</p>
      </section>

      <div class="cr-output" ref="result" tabindex="-1" :aria-busy="!!request">
        <ReviewReport v-if="report" :report="report" />
        <section v-else class="panel cr-empty cr-screen">
          <h3>审查报告</h3>
          <div class="cr-guide">
            <div role="status">
              <h4>{{ request ? '正在审查合同…' : '提交后在这里查看报告' }}</h4>
              <p>{{ request ? '审查可能需要几分钟，请保持页面打开。' : '报告会列出核验结果、修改建议和对应法条。' }}</p>
            </div>
            <ol>
              <li><Document aria-hidden="true" /><strong>提取条款</strong><span>按段落整理脱敏摘录</span></li>
              <li><Search aria-hidden="true" /><strong>审查风险</strong><span>结合条款检索法律依据</span></li>
              <li><DocumentChecked aria-hidden="true" /><strong>核验依据</strong><span>区分已核验与待补证事项</span></li>
            </ol>
          </div>
          <footer><Collection aria-hidden="true" />脱敏报告可下载为 Markdown 或打印为 PDF</footer>
        </section>
      </div>
    </div>
  </section>
</template>
