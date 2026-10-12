import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import DynamicViewRenderer from './DynamicViewRenderer.vue'
import ProvenanceBadge from '@/components/ProvenanceBadge.vue'

const Passthrough = {
  props: ['type', 'effect'],
  template: '<span class="stub-tag" :data-type="type" :data-effect="effect"><slot /></span>'
}

const stubs = {
  'el-tag': Passthrough,
  'el-scrollbar': { template: '<div><slot /></div>' },
  'el-icon': { template: '<i><slot /></i>' },
  Right: { template: '<span />' },
  VChart: { template: '<div class="chart-stub" />' }
}

const mountRenderer = (props) =>
  shallowMount(DynamicViewRenderer, {
    props: {
      title: 'DSL 视图',
      symbol: 'BTCUSDT',
      data: {},
      ...props
    },
    global: { stubs: { ...stubs, ProvenanceBadge } }
  })

describe('DynamicViewRenderer', () => {
  it.each([
    [{ klines: [] }, '暂无 K 线样本'],
    [{ klines: [{}] }, '暂不绘图']
  ])('does not draw empty or invalid K line evidence', (data, explanation) => {
    const wrapper = mountRenderer({ type: 'KLINE_TREND', data })
    expect(wrapper.find('[role="status"]').text()).toContain(explanation)
    expect(wrapper.find('[role="img"]').exists()).toBe(false)
    expect(wrapper.find('.kline-summary').exists()).toBe(false)
  })

  it('discloses unknown volume without hiding valid price evidence', () => {
    const wrapper = mountRenderer({
      type: 'KLINE_TREND',
      data: {
        klines: [{ openTime: 1781740800000, open: 100, high: 110, low: 95, close: 105 }]
      }
    })
    expect(wrapper.find('[role="status"]').text()).toContain('1 条 K 线成交量未知')
    expect(wrapper.find('[role="img"]').exists(), wrapper.html()).toBe(true)
  })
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

  it('labels synthetic orderbook data instead of presenting it as live depth', () => {
    const wrapper = mountRenderer({
      type: 'ORDERBOOK_SNAPSHOT',
      data: { synthetic: true, bids: [[100, 2]], asks: [[102, 3]] }
    })

    expect(wrapper.find('.provenance-badge').text()).toContain('SYNTHETIC')
    expect(wrapper.find('.synthetic-warning').text()).toContain('合成数据')
  })
})
