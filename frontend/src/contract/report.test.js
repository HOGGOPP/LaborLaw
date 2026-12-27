import { describe, expect, it } from 'vitest'
import partial from '../../../backend/src/test/resources/contract/fixtures/sample-report-partial.json'
import pass from '../../../backend/src/test/resources/contract/fixtures/sample-report-pass.json'
import insufficient from '../../../backend/src/test/resources/contract/fixtures/sample-report-insufficient.json'
import { presentReport } from './report'
import { reportMarkdown } from './export'

describe('公开报告与脱敏导出', () => {
  it.each(['HIGH', 'MEDIUM', 'LOW', 'MISSING', 'PASS'])('展示已核验级别 %s', level => {
    const issue = { ...pass.issues[0], level }
    const report = presentReport({ ...pass, issues: [issue], overallLevel: level }, 'FULL')
    expect(report.badges.map(b => b.code)).toEqual([level])
    expect(report.groups[0].items[0].level).toBe(level)
  })

  it.each([
    ['UNVERIFIED', 'LOW'], ['UNVERIFIED', 'MISSING'], ['UNVERIFIED', null],
    ['UNVERIFIED', undefined], ['VERIFIED', null], ['VERIFIED', undefined]
  ])('即使总评和引用未同步，也把 %s / %s 隔离为待补证', (verificationStatus, level) => {
    const issue = { ...pass.issues[0], verificationStatus, level }
    if (level === undefined) delete issue.level
    const report = presentReport({ ...pass, issues: [issue], overallLevel: level }, 'FULL')
    expect(report.groups.map(g => g.title)).toEqual(['待补证（未核验）'])
    expect(report.badges.map(b => b.code)).toEqual(['INSUFFICIENT'])
    expect(report.citations).toEqual([])
    expect(report.trace.citationNos).toEqual([])
    expect(reportMarkdown(report)).not.toMatch(/低风险|缺失必备条款|已核验|法律依据|通过/)
  })

  it('片段不推断必备条款缺失，部分核验不标示通过', () => {
    const missing = { ...pass.issues[0], clauseId: null, level: 'MISSING', ruleId: 'MISSING_EMPLOYER' }
    const data = { ...pass, issues: [missing], overallLevel: 'MISSING' }
    expect(presentReport(data, 'FULL').groups[0].items[0].title).toBe('用人单位信息')
    expect(presentReport(data, 'EXCERPT').groups[0].items[0].level).toBe('UNVERIFIED')
    expect(presentReport({ ...pass, status: 'PARTIAL', overallLevel: null }).badges)
      .toEqual([{ code: 'PARTIAL', label: '部分完成' }])
  })

  it('证据不足且没有项目时不给出确定风险或通过结论', () => {
    const report = presentReport({ ...insufficient, clauses: [], issues: [] })
    expect(report.groups).toEqual([])
    expect(reportMarkdown(report)).toContain('证据不足')
    expect(reportMarkdown(report)).not.toMatch(/风险|通过|法律依据/)
  })

  it('只投影三个阶段的枚举、非负指标和实际公开的引用', () => {
    const trace = structuredClone(partial.review_trace)
    trace.stages[0].reason_code = 'sensitive'
    trace.stages[1].prompt = 'sensitive'
    trace.public_citation_nos.push(99, 'sensitive')
    const project = () => presentReport({ ...partial, review_trace: trace }).trace
    expect(project().citationNos).toEqual([1, 2])
    expect(JSON.stringify(project())).not.toContain('sensitive')
    trace.stages[0].elapsed_ms = 'sensitive'
    expect(project()).toBeNull()
    trace.stages[0].elapsed_ms = 0
    trace.stages[1].status = '__proto__'
    expect(project()).toBeNull()
    expect(presentReport({ ...partial, review_trace: { version: 2 } }).trace).toBeNull()
  })

  it('导出仅含脱敏字段和引用，阻断 HTML、Markdown、自动链接和换行注入', () => {
    const attack = '<img src=x>\n# 标题\r\n![图](https://evil.test) [a](javascript:x) &lt; \u2028``` www.evil.test a@b.co'
    const data = structuredClone(partial)
    data.text = data.reviewId = data.review_trace.prompt = data.clauses[0].text = 'private'
    data.summary = data.issues[0].reason = data.issues[0].suggestion = attack
    data.clauses[0].title = data.clauses[0].redactedExcerpt = data.citations[0].quote = attack
    data.citations[1].paragraphNo = null
    const markdown = reportMarkdown(presentReport(data, 'EXCERPT'))
    expect(markdown).not.toMatch(/private|<img|\n# 标题|!\[|\]\(|https:|javascript:|www\.|a@b|&lt;|```|第null款/)
    expect(markdown).toContain('&#60;img')
    expect(markdown).toContain('第十九条第1款')
    expect(markdown).toContain('版本 ID 1001 · 2013-07-01 生效')
    expect(markdown).toContain(partial.citations[1].quote)
    expect(markdown).toContain(partial.disclaimer)
    expect(markdown).not.toContain('EXTRACT')
  })
})
