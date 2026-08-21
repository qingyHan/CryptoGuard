import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import LoadErrorPlaceholder from './LoadErrorPlaceholder.vue'

const stubs = {
  'el-empty': { props: ['description'], template: '<div>{{ description }}<slot /></div>' },
  'el-button': {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-skeleton': { template: '<div><slot name="template" /></div>' },
  'el-skeleton-item': { template: '<i />' }
}

describe('LoadErrorPlaceholder', () => {
  it('renders an actionable empty state', async () => {
    const wrapper = mount(LoadErrorPlaceholder, {
      props: {
        empty: true,
        emptyText: '当前筛选没有结果',
        emptyActionText: '重新加载'
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('当前筛选没有结果')
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('empty-action')).toHaveLength(1)
  })

  it('renders a chart-shaped skeleton for chart-heavy workspaces', () => {
    const wrapper = mount(LoadErrorPlaceholder, {
      props: { loading: true, skeletonVariant: 'chart' },
      global: { stubs }
    })

    expect(wrapper.find('.skeleton-wrapper').classes()).toContain('is-chart')
    expect(wrapper.find('.chart-skeleton__plot').exists()).toBe(true)
    expect(wrapper.findAll('.chart-skeleton__plot span')).toHaveLength(7)
  })
})
