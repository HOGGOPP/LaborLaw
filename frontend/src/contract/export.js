// 每个外部值只占一行。保留中文可读性，编码 Markdown、HTML 和自动链接分隔符。
function escapeText(value) {
  return String(value)
    .replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029\u202a-\u202e\u2066-\u2069]/g, ' ')
    .trim()
    .replace(/[&<>"'\\`*_{}[\]()#+.!|~^$=:@/%]/g, c => `&#${c.charCodeAt(0)};`)
    .replace(/^-/, '&#45;')
}

export function reportMarkdown(report) {
  const lines = [
    '# 劳动合同审查报告',
    `${report.scope} · 审查基准日 ${escapeText(report.date)}`,
    `**${report.badges.map(b => b.label).join(' · ')}**`,
    escapeText(report.summary)
  ]

  for (const { title, items } of report.groups) {
    lines.push(`## ${title}（${items.length}）`)
    for (const item of items) {
      lines.push(
        `### ${item.label} · ${escapeText(item.title)}`,
        escapeText(item.reason),
        `**建议** ${escapeText(item.suggestion)}`
      )
      if (item.citations.length) lines.push('依据 ' + item.citations.map(c => `〔${c.no}〕`).join('、'))
    }
  }
  if (report.clauses.length) {
    lines.push('## 脱敏条款')
    for (const clause of report.clauses) {
      lines.push(`### 第 ${clause.paragraph} 段 · ${escapeText(clause.title)}`, escapeText(clause.excerpt))
    }
  }
  if (report.citations.length) {
    lines.push('## 法律依据')
    for (const c of report.citations) {
      lines.push(
        `### 〔${c.no}〕${escapeText(c.source)} ${escapeText(c.location)}`,
        `版本 ID ${c.version} · ${escapeText(c.date)} 生效`,
        `> ${escapeText(c.quote)}`
      )
    }
  }
  lines.push('---', report.disclaimer)
  return lines.join('\n\n') + '\n'
}

export function downloadMarkdown(report) {
  const blob = new Blob([reportMarkdown(report)], { type: 'text/markdown;charset=utf-8' })
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob)
  link.download = '劳动合同审查报告.md'
  try {
    link.click()
  } finally {
    setTimeout(() => URL.revokeObjectURL(link.href), 1000)
  }
}
