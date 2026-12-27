const labels = {
  PARTIAL: '部分完成', INSUFFICIENT: '证据不足',
  HIGH: '高风险', MEDIUM: '中风险', LOW: '低风险', MISSING: '缺失必备条款',
  PASS: '通过', UNVERIFIED: '待补证'
}
const sections = [
  { title: '已核验风险', levels: ['HIGH', 'MEDIUM', 'LOW'] },
  { title: '缺失必备条款', levels: ['MISSING'] },
  { title: '待补证（未核验）', levels: ['UNVERIFIED'] },
  { title: '已核验通过', levels: ['PASS'] }
]
const mandatory = {
  MISSING_EMPLOYER: '用人单位信息', MISSING_EMPLOYEE: '劳动者信息',
  MISSING_TERM: '劳动合同期限', MISSING_WORK_CONTENT_AND_LOCATION: '工作内容和工作地点',
  MISSING_HOURS_AND_LEAVE: '工作时间和休息休假', MISSING_REMUNERATION: '劳动报酬',
  MISSING_SOCIAL_INSURANCE: '社会保险', MISSING_LABOR_PROTECTION: '劳动保护',
  MISSING_OTHER_REQUIRED: '其他必备事项'
}
const reasons = new Set([
  'NO_CLAUSES', 'LOW_CONFIDENCE', 'INSUFFICIENT_EVIDENCE', 'AMBIGUOUS_PROVISION',
  'REPEALED_PROVISION', 'INVALID_VERSION', 'UNSUPPORTED_CLAIM', 'QUERY_LIMIT',
  'TIMEOUT', 'RETRIEVAL_FAILED', 'GENERATION_FAILED', 'INVALID_OUTPUT', 'AUDIT_FAILED'
])
const stageNames = ['EXTRACT', 'REVIEW', 'AUDIT']
const stageStatus = { COMPLETED: '已完成', PARTIAL: '部分完成', SKIPPED: '已跳过', FAILED: '失败' }
const isCount = n => Number.isSafeInteger(n) && n >= 0
const plain = value => typeof value === 'string' ? value : ''

function publicTrace(trace, citations) {
  if (trace?.version !== 1 || !Array.isArray(trace.stages) || trace.stages.length !== 3) return null
  const stages = []
  for (const [index, stage] of trace.stages.entries()) {
    if (stage?.name !== stageNames[index] || !Object.hasOwn(stageStatus, plain(stage.status))
        || ![stage.elapsed_ms, stage.input_count, stage.output_count].every(isCount)) return null
    stages.push({
      name: stage.name,
      status: stageStatus[stage.status],
      elapsed: stage.elapsed_ms,
      input: stage.input_count,
      output: stage.output_count,
      reason: reasons.has(stage.reason_code) ? stage.reason_code : ''
    })
  }
  const nos = new Set(Array.isArray(trace.public_citation_nos) ? trace.public_citation_nos : [])
  return { stages, citationNos: citations.map(c => c.no).filter(no => nos.has(no)) }
}

function publicCitation(c) {
  const paragraph = isCount(c.paragraphNo) && c.paragraphNo > 0 ? `第${c.paragraphNo}款` : ''
  return {
    no: c.citationNo,
    label: plain(c.sourceLabel) || plain(c.sourceTitle),
    source: plain(c.sourceTitle),
    location: plain(c.articleNo) + paragraph,
    version: isCount(c.documentVersionId) ? c.documentVersionId : '',
    date: plain(c.effectiveDate),
    quote: plain(c.quote)
  }
}

function issueLevel(issue, status, scope) {
  // 未核验项可能保留旧占位级别，公开序列化后也可能为 null 或缺失。
  if (issue.verificationStatus !== 'VERIFIED' || status === 'INSUFFICIENT') return 'UNVERIFIED'
  if (issue.level === 'MISSING' && scope === 'FULL') return 'MISSING'
  return ['HIGH', 'MEDIUM', 'LOW', 'PASS'].includes(issue.level) ? issue.level : 'UNVERIFIED'
}

// 视图、打印和 Markdown 使用同一份公开字段，不接收合同输入或按偏移截取原文。
export function presentReport(data, scope) {
  if (!['COMPLETED', 'PARTIAL', 'INSUFFICIENT'].includes(data?.status)
      || ![data.clauses, data.issues, data.citations].every(Array.isArray)) {
    throw new Error('无效的审查报告')
  }

  const clauses = data.clauses.map(c => ({
    title: plain(c.title), paragraph: isCount(c.paragraphIndex) ? c.paragraphIndex + 1 : '',
    excerpt: plain(c.redactedExcerpt)
  }))
  const titles = new Map(data.clauses.map((c, i) => [c.clauseId, clauses[i].title]))
  const sources = new Map(data.citations
    .filter(c => isCount(c.citationNo) && c.citationNo > 0)
    .map(c => [c.citationNo, publicCitation(c)]))
  const used = new Set()
  const items = data.issues.map(issue => {
    const level = issueLevel(issue, data.status, scope)
    const pending = level === 'UNVERIFIED'
    const nos = !pending && Array.isArray(issue.citationNos) ? issue.citationNos : []
    const citations = nos.map(no => sources.get(no)).filter(Boolean)
    citations.forEach(c => used.add(c.no))
    const key = plain(issue.ruleId)
    return {
      level, label: labels[level],
      title: titles.get(issue.clauseId) || (Object.hasOwn(mandatory, key) ? mandatory[key] : '审查事项'),
      reason: plain(issue.reason),
      suggestion: plain(issue.suggestion),
      reasonCode: pending && reasons.has(issue.unverifiedReasonCode) ? issue.unverifiedReasonCode : '',
      citations
    }
  })
  const groups = sections.map(({ title, levels }) => ({
    title, items: items.filter(item => levels.includes(item.level))
  })).filter(group => group.items.length)
  const citations = [...sources.values()].filter(c => used.has(c.no))

  const verified = items.filter(item => item.level !== 'UNVERIFIED')
  const badges = []
  if (!verified.length) {
    badges.push('INSUFFICIENT')
  } else {
    const partial = data.status === 'PARTIAL' || verified.length < items.length
    if (partial) badges.push('PARTIAL')
    const level = data.overallLevel
    if (verified.some(item => item.level === level) && (level !== 'PASS'
        || (!partial && verified.every(item => item.level === 'PASS')))) badges.push(level)
  }
  return {
    scope: scope === 'FULL' ? '完整合同' : '合同片段',
    date: plain(data.asOfDate),
    badges: badges.map(code => ({ code, label: labels[code] })),
    summary: plain(data.summary),
    groups, clauses, citations,
    trace: publicTrace(data.review_trace, citations),
    disclaimer: '本报告仅供参考，不构成正式法律意见。'
  }
}
