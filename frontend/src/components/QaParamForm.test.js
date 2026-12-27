import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ElementPlus from 'element-plus'
import QaParamForm from './QaParamForm.vue'

const PARENT_ANSWER_ID = '01K10000000000000000000000'

function mountForm(props = {}) {
  return mount(QaParamForm, {
    props: {
      parentAnswerId: PARENT_ANSWER_ID,
      missingParams: [],
      ...props
    },
    global: { plugins: [ElementPlus] }
  })
}

describe('QaParamForm', () => {
  it('validates integer, decimal, date, and enum constraints before emitting', async () => {
    const wrapper = mountForm({
      missingParams: [
        {
          item_id: 'i2',
          tool: 'calc_double_wage',
          key: 'unpaid_months',
          type: 'integer',
          label: '差额月数',
          required: true,
          format: 'months',
          constraints: { min: 1, max: 11 }
        },
        {
          item_id: 'i2',
          tool: 'calc_double_wage',
          key: 'monthly_wage',
          type: 'decimal',
          label: '月工资',
          required: true,
          format: 'money',
          constraints: { min: 0, scale: 2 }
        },
        {
          item_id: 'i2',
          tool: 'calc_deadline',
          key: 'event_date',
          type: 'date',
          label: '起算日期',
          required: true,
          format: 'yyyy-MM-dd'
        },
        {
          item_id: 'i2',
          tool: 'calc_deadline',
          key: 'applicant',
          type: 'enum',
          label: '申请主体',
          required: true,
          format: 'single',
          options: ['EMPLOYER', 'INDIVIDUAL']
        }
      ]
    })

    // Empty submit triggers required errors.
    await wrapper.get('form').trigger('submit')
    expect(wrapper.emitted('submit-params')).toBeUndefined()
    expect(wrapper.get('[data-testid="qa-param-error-unpaid_months"]').text()).toContain('请填写')
    expect(wrapper.get('[data-testid="qa-param-error-monthly_wage"]').text()).toContain('请填写')
    expect(wrapper.get('[data-testid="qa-param-error-event_date"]').text()).toContain('请填写')
    expect(wrapper.get('[data-testid="qa-param-error-applicant"]').text()).toContain('请填写')

    // Invalid bounds and formats.
    await wrapper.get('[data-testid="qa-param-input-unpaid_months"]').setValue('12')
    await wrapper.get('[data-testid="qa-param-input-monthly_wage"]').setValue('8000.123')
    await wrapper.get('[data-testid="qa-param-input-event_date"]').setValue('2026-02-30')
    await wrapper.get('[data-testid="qa-param-input-applicant"]').setValue('INDIVIDUAL')
    await wrapper.get('form').trigger('submit')

    expect(wrapper.emitted('submit-params')).toBeUndefined()
    expect(wrapper.get('[data-testid="qa-param-error-unpaid_months"]').text()).toContain('不能大于 11')
    expect(wrapper.get('[data-testid="qa-param-error-monthly_wage"]').text()).toContain('最多保留 2 位小数')
    // Native date inputs sanitize impossible calendar dates like 2026-02-30 to empty string.
    expect(wrapper.get('[data-testid="qa-param-error-event_date"]').text()).toMatch(/请填写|有效日期/)

    // Valid values emit exact trimmed strings.
    await wrapper.get('[data-testid="qa-param-input-unpaid_months"]').setValue('3')
    await wrapper.get('[data-testid="qa-param-input-monthly_wage"]').setValue('8000.50')
    await wrapper.get('[data-testid="qa-param-input-event_date"]').setValue('2026-07-26')
    await wrapper.get('form').trigger('submit')

    expect(wrapper.emitted('submit-params')).toEqual([[{
      parentAnswerId: PARENT_ANSWER_ID,
      itemId: 'i2',
      params: {
        unpaid_months: '3',
        monthly_wage: '8000.50',
        event_date: '2026-07-26',
        applicant: 'INDIVIDUAL'
      }
    }]])
  })

  it('ignores malformed item IDs and shows confirmed parameter count', () => {
    const wrapper = mountForm({
      confirmedCounts: { i2: 1 },
      missingParams: [
        {
          item_id: 'bad-id-99999',
          tool: 'calc_double_wage',
          key: 'unpaid_months',
          type: 'integer',
          label: '非法项',
          required: true
        },
        {
          item_id: 'i2',
          tool: 'calc_double_wage',
          key: 'unpaid_months',
          type: 'integer',
          label: '差额月数',
          required: true,
          constraints: { min: 1, max: 11 }
        }
      ]
    })

    expect(wrapper.findAll('form')).toHaveLength(1)
    expect(wrapper.text()).toContain('已保留 1 项已确认参数')
    expect(wrapper.text()).toContain('仅保存在当前页面内存')
    expect(wrapper.text()).not.toContain('非法项')
  })

  it('clears draft values when parentAnswerId changes', async () => {
    const wrapper = mountForm({
      missingParams: [
        {
          item_id: 'i2',
          tool: 'calc_double_wage',
          key: 'monthly_wage',
          type: 'decimal',
          label: '月工资',
          required: true,
          format: 'money',
          constraints: { min: 0, scale: 2 }
        }
      ]
    })

    await wrapper.get('[data-testid="qa-param-input-monthly_wage"]').setValue('9000')
    await wrapper.setProps({ parentAnswerId: '01K20000000000000000000000' })
    expect(wrapper.get('[data-testid="qa-param-input-monthly_wage"]').element.value).toBe('')
  })

  it('rejects negative values and non-integers for numeric constraints', async () => {
    const wrapper = mountForm({
      missingParams: [
        {
          item_id: 'i2',
          tool: 'calc_severance',
          key: 'service_months',
          type: 'integer',
          label: '工作月数',
          required: true,
          format: 'months',
          constraints: { min: 0 }
        },
        {
          item_id: 'i2',
          tool: 'calc_double_wage',
          key: 'monthly_wage',
          type: 'decimal',
          label: '月工资',
          required: true,
          format: 'money',
          constraints: { min: 0, scale: 2 }
        }
      ]
    })

    await wrapper.get('[data-testid="qa-param-input-service_months"]').setValue('2.5')
    await wrapper.get('[data-testid="qa-param-input-monthly_wage"]').setValue('-100')
    await wrapper.get('form').trigger('submit')

    expect(wrapper.emitted('submit-params')).toBeUndefined()
    expect(wrapper.get('[data-testid="qa-param-error-service_months"]').text()).toContain('整数')
    expect(wrapper.get('[data-testid="qa-param-error-monthly_wage"]').text()).toContain('不能小于 0')
  })
})
