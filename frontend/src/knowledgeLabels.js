const types = {
  LAW: '法律', JUDICIAL_INTERPRETATION: '司法解释',
  POLICY: '政策', FAQ: '常见问题', SAMPLE_CONTRACT: '合同范本', USER_CONTRIBUTION: '用户投稿'
}
const statuses = {
  PUBLISHED: '已发布', DRAFT: '草稿', DISABLED: '已停用', INDEXED: '已索引',
  ACTIVE: '生效中', SUPERSEDED: '已替代', DELETED: '已删除'
}

export const documentTypeOptions = Object.entries(types).map(([value, label]) => ({ value, label }))
export const documentTypeLabel = type => types[type] || type || '—'
export const statusLabel = value => statuses[value?.toUpperCase()] || value || '—'
export const statusOptionsFor = values => values.map(value => ({ value, label: statusLabel(value) }))
export const statusTagType = value => ({
  PUBLISHED: 'success', INDEXED: 'success', ACTIVE: 'success',
  DISABLED: 'danger', SUPERSEDED: 'warning'
})[value?.toUpperCase()] || 'info'
