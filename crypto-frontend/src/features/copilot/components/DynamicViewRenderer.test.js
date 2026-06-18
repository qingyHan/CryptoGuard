import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DynamicViewRenderer from './DynamicViewRenderer.vue'

const Passthrough = {
  props: ['type', 'effect'],
  template: '<span class="stub-tag" :data-type="type" :data-effect="effect"><slot /></span>'
}

const stubs = {
  'el-tag': Passthrough,
  'el-scrollbar': { template: '<div><slot /></div>' },
  'el-icon': { template: '<i><slot /></i>' },
  Right: { template: '<span />' },
  'v-chart': { template: '<div class="chart-stub" />' }
}

const mountRenderer = (props) =>
  shallowMount(DynamicViewRenderer, {
    props: {
      title: 'DSL 视图',
      symbol: 'BTCUSDT',
      data: {},
      ...props
    },
    global: { stubs }
  })

describe('DynamicViewRenderer', () => {
  it('renders registered view metadata from the registry', () => {
    const wrapper = mountRenderer({
      type: 'ORDERBOOK_SNAPSHOT',
      data: {
        bids: [[100, 2]],
        asks: [[102, 3]]
      }
    })

    expect(wrapper.find('.view-title').text()).toBe('DSL 视图')
    expect(wrapper.find('.stub-tag').text()).toBe('盘口深度图')
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe('warning')
    expect(wrapper.find('.pulse-dot').classes()).toContain('orderbook-snapshot')
    expect(wrapper.find('.depth-summary').text()).toContain('中间价')
  })

  it('falls back to formatted JSON for unknown view types', () => {
    const wrapper = mountRenderer({
      type: 'CUSTOM_PANEL',
      data: { alpha: 1, nested: { beta: true } }
    })

    expect(wrapper.find('.stub-tag').text()).toBe('量化数据看板')
    expect(wrapper.find('.stub-tag').attributes('data-type')).toBe('info')
    expect(wrapper.find('.json-code').text()).toContain('"alpha": 1')
    expect(wrapper.find('.json-code').text()).toContain('"beta": true')
  })
})
