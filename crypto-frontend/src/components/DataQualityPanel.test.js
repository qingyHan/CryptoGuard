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
  it('treats UNKNOWN incident state as visible operational risk', () => {
    const wrapper = mountPanel({
      incident: {
        status: 'UNKNOWN',
        statusReason: 'primaryEvidence=unavailable,error=clickhouse unavailable',
        sourceLabel: '发布门禁'
      }
    })

    const incidentTag = wrapper
      .findAll('.el-tag-stub')
      .find((tag) => tag.text().includes('事件态 UNKNOWN'))

    expect(incidentTag?.attributes('data-type')).toBe('warning')
    expect(wrapper.text()).toContain('primaryEvidence=unavailable,error=clickhouse unavailable')
    expect(wrapper.text()).toContain('事件来源')
    expect(wrapper.text()).toContain('发布门禁')
    expect(wrapper.find('[data-testid="dq-incident-status"]').classes()).toContain('warning')
    expect(wrapper.find('[data-testid="dq-incident-reason"]').classes()).toContain('warning')
  })
})
