import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import LoadErrorPlaceholder from './LoadErrorPlaceholder.vue'

const stubs = {
  'el-result': {
    props: ['title', 'subTitle'],
    template: '<div>{{ title }} {{ subTitle }}<slot name="extra" /></div>'
  },
  'el-alert': { props: ['title'], template: '<div role="alert">{{ title }}</div>' },
  'el-empty': { props: ['description'], template: '<div>{{ description }}<slot /></div>' },
  'el-button': {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
  },
  'el-skeleton': { template: '<div><slot name="template" /></div>' },
  'el-skeleton-item': { template: '<i />' }
}

describe('LoadErrorPlaceholder', () => {
  it('preserves source-specific degradation detail supplied by a workspace', () => {
    const wrapper = mount(LoadErrorPlaceholder, {
      props: { dataState: { state: 'degraded' }, warningText: '市场价格不可用，其余数据保留' },
      slots: { default: 'pipeline available' },
      global: { stubs }
    })
    expect(wrapper.get('[role="alert"]').text()).toBe('市场价格不可用，其余数据保留')
    expect(wrapper.text()).toContain('pipeline available')
  })
  it('hides restricted content and retry even when legacy flags disagree', () => {
    const wrapper = mount(LoadErrorPlaceholder, {
      props: { loading: true, dataState: { state: 'permission-denied', retryable: true } },
      slots: { default: 'restricted rows' },
      global: { stubs }
    })
    expect(wrapper.text()).toContain('无权访问此数据')
    expect(wrapper.text()).not.toContain('restricted rows')
    expect(wrapper.find('button').exists()).toBe(false)
  })

  it.each(['stale', 'degraded'])('keeps available content with a visible %s warning', (state) => {
    const wrapper = mount(LoadErrorPlaceholder, {
      props: { dataState: { state } },
      slots: { default: 'available rows' },
      global: { stubs }
    })
    expect(wrapper.text()).toContain('available rows')
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
  })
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
