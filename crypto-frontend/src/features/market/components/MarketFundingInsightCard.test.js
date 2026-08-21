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

    expect(wrapper.text()).toContain('等待采集器生成小时事实')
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
