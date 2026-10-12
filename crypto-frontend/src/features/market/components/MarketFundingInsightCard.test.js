import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import MarketFundingInsightCard from './MarketFundingInsightCard.vue'

vi.mock('vue-echarts', () => ({
  default: {
    name: 'VChart',
    props: ['option'],
    template: '<div class="chart" />'
  }
}))

const stubs = {
  'el-card': { template: '<section><header><slot name="header" /></header><slot /></section>' },
  'el-tag': { template: '<span class="tag"><slot /></span>' },
  'el-button': { template: '<button><slot /></button>' },
  'el-skeleton': { template: '<div class="skeleton" />' },
  'el-alert': {
    props: ['title', 'description'],
    template: '<div class="alert">{{ title }} {{ description }}</div>'
  },
  'el-empty': { props: ['description'], template: '<div class="empty">{{ description }}</div>' }
}

const latest = {
  exchange: 'binance',
  source: 'binance-premium-index',
  fundingIntervalHours: 8,
  fundingRate: 0.0001,
  annualizedRate: 0.1095,
  markPrice: 60010,
  indexPrice: 60000,
  basisRate: 0.0001667,
  nextFundingTime: '2026-08-13T16:00:00'
}

describe('MarketFundingInsightCard', () => {
  it('缺失指标和结算时间不伪装成零或当前时间，真实零保留', () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: {
        latest: { fundingRate: null, annualizedRate: '', basisRate: 0 },
        provenance: 'OBSERVED'
      },
      global: { stubs }
    })
    expect(wrapper.findAll('.funding-metric strong').map((node) => node.text())).toEqual([
      '—',
      '—',
      '0.000%',
      '—'
    ])
    expect(wrapper.findAll('.funding-metric small')[2].text()).toBe('— / —')
    wrapper.unmount()
  })

  it('图表缺失数值保留断点，丢弃无时间记录并保留零值', () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: {
        latest,
        history: [
          { bucketTime: '2026-08-13T08:00:00', fundingRate: null, basisRate: '' },
          { bucketTime: '2026-08-13T07:00:00', fundingRate: 0, basisRate: 0 },
          { fundingRate: 1 },
          null
        ]
      },
      global: { stubs }
    })
    const option = wrapper.findComponent({ name: 'VChart' }).props('option')
    expect(option.series[0].data).toEqual([0, null])
    expect(option.series[1].data).toEqual([0, null])
    expect(option.tooltip.valueFormatter(null)).toBe('—')
    expect(option.tooltip.valueFormatter(0)).toBe('0.0000%')
    expect(option.xAxis.data).toHaveLength(2)
    wrapper.unmount()
  })
  it('renders observed metrics and a history chart without implying returns', () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: {
        latest,
        history: [
          { ...latest, bucketTime: '2026-08-13T07:00:00' },
          { ...latest, fundingRate: -0.0002, basisRate: -0.0003, bucketTime: '2026-08-13T08:00:00' }
        ],
        count: 2,
        provenance: 'OBSERVED'
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('已观测小时事实')
    expect(wrapper.text()).toContain('0.0100%')
    expect(wrapper.text()).toContain('10.95%')
    expect(wrapper.text()).toContain('不构成收益承诺')
    expect(wrapper.findComponent({ name: 'VChart' }).props('option').series).toHaveLength(2)
  })

  it('renders an explicit no-sample state', () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: { provenance: 'NO_SAMPLE' },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('暂无已观测资金费率样本')
    expect(wrapper.text()).not.toContain('等待采集器')
    expect(wrapper.find('.chart').exists()).toBe(false)
  })

  it('does not crash when history has an invalid runtime shape', () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: { provenance: 'OBSERVED', history: { invalid: true } },
      global: { stubs }
    })

    expect(wrapper.find('.chart').exists()).toBe(false)
  })

  it('renders a retryable error and emits refresh', async () => {
    const wrapper = mount(MarketFundingInsightCard, {
      props: { error: 'upstream unavailable' },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('资金费率数据加载失败')
    expect(wrapper.text()).toContain('upstream unavailable')
    await wrapper.get('button').trigger('click')
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })
})
