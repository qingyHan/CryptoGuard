import { shallowMount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import DataQualityPanel from './DataQualityPanel.vue'

const tagStub = {
  props: ['type'],
  template: '<span class="el-tag-stub" :data-type="type"><slot /></span>'
}

const mountPanel = (props = {}) =>
  shallowMount(DataQualityPanel, {
    props,
    global: {
      stubs: {
        'el-tag': tagStub,
        VChart: { template: '<div />' }
      }
    }
  })

describe('DataQualityPanel', () => {
  it('将内部事件码转换为可理解的运行状态与原因', () => {
    const wrapper = mountPanel({
      incident: {
        status: 'UNKNOWN',
        statusReason: 'primaryEvidence=unavailable,error=clickhouse unavailable',
        sourceLabel: '发布门禁'
      }
    })

    const incidentTag = wrapper
      .findAll('.el-tag-stub')
      .find((tag) => tag.text().includes('事件态 待确认'))

    expect(incidentTag?.attributes('data-type')).toBe('warning')
    expect(wrapper.text()).toContain('核心证据不可用；原因：clickhouse unavailable')
    expect(wrapper.text()).toContain('事件来源')
    expect(wrapper.text()).toContain('发布门禁')
    expect(wrapper.find('[data-testid="dq-incident-status"]').classes()).toContain('warning')
    expect(wrapper.find('[data-testid="dq-incident-reason"]').classes()).toContain('warning')
  })

  it('不向界面泄漏发布门禁内部字段名', () => {
    const wrapper = mountPanel({
      incident: {
        status: 'UNKNOWN',
        statusReason: 'releaseGateDqQuarantine=missing'
      }
    })

    expect(wrapper.text()).toContain('发布门禁尚未取得隔离状态')
    expect(wrapper.text()).not.toContain('releaseGateDqQuarantine')
    expect(wrapper.text()).toContain('自动托管')
  })

  it('面对异常趋势载荷仍能渲染数据质量面板', () => {
    expect(() => mountPanel({ dqTrend: {}, sourceTrend: null })).not.toThrow()
  })
})
