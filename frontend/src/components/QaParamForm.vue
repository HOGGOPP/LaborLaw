<script setup>
import { computed, reactive, useId, watch } from 'vue'
import { EditPen, Lock } from '@element-plus/icons-vue'

const props = defineProps({
  parentAnswerId: { type: String, required: true },
  missingParams: { type: Array, required: true },
  confirmedCounts: { type: Object, default: () => ({}) },
  disabled: Boolean
})

const emit = defineEmits(['submit-params'])
const formIdPrefix = useId()

const SAFE_ITEM_ID = /^(?:i|q|item[-_]?)[1-9][0-9]{0,2}$/
const TOOL_LABELS = {
  calc_double_wage: '二倍工资差额计算',
  calc_severance: '经济补偿金计算',
  calc_deadline: '法定时限计算'
}
const OPTION_LABELS = {
  EMPLOYER: '用人单位',
  INDIVIDUAL: '劳动者 / 个人'
}

const groups = computed(() => {
  const byItem = new Map()
  for (const raw of props.missingParams || []) {
    if (!raw || typeof raw !== 'object') continue
    if (typeof raw.item_id !== 'string' || !SAFE_ITEM_ID.test(raw.item_id)) continue
    if (typeof raw.key !== 'string' || !raw.key.trim()) continue
    const label = typeof raw.label === 'string' && raw.label.trim() ? raw.label.trim() : raw.key
    if (!byItem.has(raw.item_id)) {
      const toolLabel = Object.prototype.hasOwnProperty.call(TOOL_LABELS, raw.tool)
        ? TOOL_LABELS[raw.tool]
        : null
      byItem.set(raw.item_id, {
        itemId: raw.item_id,
        toolLabel,
        fields: []
      })
    }
    const constraints = raw.constraints && typeof raw.constraints === 'object' ? raw.constraints : {}
    const options = Array.isArray(raw.options)
      ? raw.options.filter(option => typeof option === 'string' && option.trim())
      : []
    byItem.get(raw.item_id).fields.push({
      key: raw.key,
      type: typeof raw.type === 'string' ? raw.type : 'text',
      label,
      required: raw.required !== false,
      format: typeof raw.format === 'string' ? raw.format : '',
      constraints,
      options
    })
  }
  return Array.from(byItem.values())
})

const drafts = reactive({})
const errors = reactive({})

function ensureItemState(itemId, fields) {
  if (!drafts[itemId]) drafts[itemId] = {}
  if (!errors[itemId]) errors[itemId] = {}
  for (const field of fields) {
    if (!(field.key in drafts[itemId])) drafts[itemId][field.key] = ''
  }
}

watch(
  () => [props.parentAnswerId, groups.value],
  ([answerId, nextGroups], prev) => {
    const answerChanged = prev && prev[0] !== answerId
    if (answerChanged) {
      for (const key of Object.keys(drafts)) delete drafts[key]
      for (const key of Object.keys(errors)) delete errors[key]
    }
    for (const group of nextGroups) {
      ensureItemState(group.itemId, group.fields)
    }
  },
  { immediate: true }
)

function isValidIsoDate(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false
  const [year, month, day] = value.split('-').map(Number)
  const date = new Date(Date.UTC(year, month - 1, day))
  return date.getUTCFullYear() === year
    && date.getUTCMonth() === month - 1
    && date.getUTCDate() === day
}

function validateField(field, rawValue) {
  const value = String(rawValue ?? '').trim()
  if (!value) {
    return field.required ? `请填写「${field.label}」` : ''
  }
  if (value.length > 64) {
    return `「${field.label}」长度不能超过 64 个字符`
  }

  const { min, max, scale } = field.constraints || {}
  if (field.type === 'integer') {
    if (!/^-?\d+$/.test(value)) return `「${field.label}」请输入整数`
    const num = Number(value)
    if (!Number.isSafeInteger(num)) return `「${field.label}」超出可计算范围`
    if (min != null && num < min) return `「${field.label}」不能小于 ${min}`
    if (max != null && num > max) return `「${field.label}」不能大于 ${max}`
    return ''
  }

  if (field.type === 'decimal') {
    if (!/^-?\d+(?:\.\d+)?$/.test(value)) return `「${field.label}」请输入有效数字`
    const num = Number(value)
    if (!Number.isFinite(num)) return `「${field.label}」超出可计算范围`
    if (min != null && num < min) return `「${field.label}」不能小于 ${min}`
    if (max != null && num > max) return `「${field.label}」不能大于 ${max}`
    if (scale != null) {
      const fraction = value.split('.')[1] || ''
      if (fraction.length > scale) return `「${field.label}」最多保留 ${scale} 位小数`
    }
    return ''
  }

  if (field.type === 'date') {
    if (!isValidIsoDate(value)) return `「${field.label}」请填写有效日期（yyyy-MM-dd）`
    return ''
  }

  if (field.type === 'enum') {
    if (field.options.length && !field.options.includes(value)) {
      return `请选择有效的「${field.label}」`
    }
    return ''
  }

  return ''
}

function fieldHint(field) {
  const parts = []
  if (field.format === 'months') parts.push('单位：月')
  if (field.format === 'money') parts.push('单位：元')
  if (field.format === 'yyyy-MM-dd') parts.push('格式：yyyy-MM-dd')
  const { min, max, scale } = field.constraints || {}
  if (min != null && max != null) parts.push(`范围 ${min}–${max}`)
  else if (min != null) parts.push(`不少于 ${min}`)
  else if (max != null) parts.push(`不超过 ${max}`)
  if (scale != null) parts.push(`最多 ${scale} 位小数`)
  return parts.join('，')
}

function inputId(itemId, key) {
  return `${formIdPrefix}-${itemId}-${key}`
}

function errorId(itemId, key) {
  return `${inputId(itemId, key)}-error`
}

function hintId(itemId, key) {
  return `${inputId(itemId, key)}-hint`
}

function optionLabel(option) {
  return OPTION_LABELS[option] || option
}

function clearError(itemId, key) {
  if (errors[itemId]?.[key]) errors[itemId][key] = ''
}

function handleSubmit(group) {
  if (props.disabled) return
  ensureItemState(group.itemId, group.fields)
  const collected = {}
  let hasError = false

  for (const field of group.fields) {
    const rawValue = drafts[group.itemId][field.key]
    const message = validateField(field, rawValue)
    errors[group.itemId][field.key] = message
    if (message) {
      hasError = true
      continue
    }
    const trimmed = String(rawValue ?? '').trim()
    if (trimmed) collected[field.key] = trimmed
  }

  if (hasError || !Object.keys(collected).length) return
  emit('submit-params', {
    parentAnswerId: props.parentAnswerId,
    itemId: group.itemId,
    params: collected
  })
}
</script>

<template>
  <section v-if="groups.length" class="panel qa-param-card" data-testid="qa-param-form"
           aria-label="补充计算参数">
    <header class="qa-param-head">
      <h3><EditPen aria-hidden="true" />补充信息以完成核验与计算</h3>
      <span class="qa-param-privacy">
        <Lock aria-hidden="true" />仅保存在当前页面内存，切换会话或刷新即清空
      </span>
    </header>

    <form v-for="group in groups" :key="group.itemId" class="qa-param-group"
          :data-item-id="group.itemId" novalidate @submit.prevent="handleSubmit(group)">
      <div class="qa-param-group-head">
        <strong>{{ group.toolLabel || '待补充事项' }}</strong>
        <code class="trace-item-id">{{ group.itemId }}</code>
        <span v-if="confirmedCounts[group.itemId]" class="qa-param-confirmed">
          已保留 {{ confirmedCounts[group.itemId] }} 项已确认参数
        </span>
      </div>

      <div class="qa-param-fields">
        <div v-for="field in group.fields" :key="field.key" class="qa-param-field">
          <label :for="inputId(group.itemId, field.key)">
            {{ field.label }}
            <span v-if="field.required" class="qa-param-required" aria-hidden="true">*</span>
          </label>

          <select v-if="field.type === 'enum'" :id="inputId(group.itemId, field.key)"
                  v-model="drafts[group.itemId][field.key]"
                  :name="field.key"
                  :required="field.required"
                  :disabled="disabled"
                  :data-testid="`qa-param-input-${field.key}`"
                  :aria-invalid="errors[group.itemId]?.[field.key] ? 'true' : undefined"
                  :aria-describedby="errors[group.itemId]?.[field.key] ? errorId(group.itemId, field.key) : undefined"
                  autocomplete="off"
                  @change="clearError(group.itemId, field.key)">
            <option value="">请选择</option>
            <option v-for="option in field.options" :key="option" :value="option">
              {{ optionLabel(option) }}
            </option>
          </select>

          <input v-else :id="inputId(group.itemId, field.key)"
                 v-model="drafts[group.itemId][field.key]"
                 :type="field.type === 'date' ? 'date' : 'text'"
                 :inputmode="field.type === 'integer' ? 'numeric' : field.type === 'decimal' ? 'decimal' : undefined"
                 :name="field.key"
                 :required="field.required"
                 :disabled="disabled"
                 :maxlength="64"
                 :placeholder="field.format === 'yyyy-MM-dd' ? 'yyyy-MM-dd' : `请输入${field.label}`"
                 :data-testid="`qa-param-input-${field.key}`"
                 :aria-invalid="errors[group.itemId]?.[field.key] ? 'true' : undefined"
                 :aria-describedby="[
                   fieldHint(field) ? hintId(group.itemId, field.key) : null,
                   errors[group.itemId]?.[field.key] ? errorId(group.itemId, field.key) : null
                 ].filter(Boolean).join(' ') || undefined"
                 autocomplete="off"
                 @input="clearError(group.itemId, field.key)" />

          <small v-if="fieldHint(field)" :id="hintId(group.itemId, field.key)" class="qa-param-hint">
            {{ fieldHint(field) }}
          </small>
          <p v-if="errors[group.itemId]?.[field.key]" :id="errorId(group.itemId, field.key)"
             class="qa-param-error" role="alert" :data-testid="`qa-param-error-${field.key}`">
            {{ errors[group.itemId][field.key] }}
          </p>
        </div>
      </div>

      <div class="qa-param-actions">
        <el-button native-type="submit" type="primary" :loading="disabled" :disabled="disabled"
                   :data-testid="`qa-param-submit-${group.itemId}`">
          补充信息并重新计算
        </el-button>
      </div>
    </form>
  </section>
</template>
