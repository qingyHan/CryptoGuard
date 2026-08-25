import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import MarketRealtimeToolbar from './MarketRealtimeToolbar.vue'
import MarketSourceCompareCard from './MarketSourceCompareCard.vue'
import MarketSummaryStrip from './MarketSummaryStrip.vue'

const Passthrough = {
  template: '<div><slot name="header" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
}

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
}

const SelectStub = {
  name: 'ElSelect',
  props: ['modelValue'],
  emits: ['update:modelValue'],
  template: '<select><slot /></select>'
}

const global = {
  stubs: {
    'el-button': ButtonStub,
    'el-button-group': Passthrough,
    'el-card': Passthrough,
    'el-checkbox-button': Passthrough,
    'el-checkbox-group': Passthrough,
    'el-icon': Passthrough,
    'el-option': { template: '<option />' },
    'el-select': SelectStub,
    'el-table': Passthrough,
    'el-table-column': { template: '<div />' },
    'el-tag': Passthrough,
    Clock: { template: '<span />' },
    Refresh: { template: '<span />' },
    VideoPlay: { template: '<span />' },
    VideoPause: { template: '<span />' },
    RealtimeStatusCard: {
      name: 'RealtimeStatusCard',
      props: ['liveLabel', 'standbyLabel'],
      template: '<section>realtime-status</section>'
    }
  }
}

describe('Market section components', () => {
  it('renders realtime toolbar state and emits commands', async () => {
    const wrapper = shallowMount(MarketRealtimeToolbar, {
      global,
      props: {
        isLive: true,
        lastUpdateTime: '18:00:00',
        refreshPlanLabel: '下次同步',
        refreshCountdown: 42,
        autoRefresh: true,
        loading: false
      }
    })

    expect(wrapper.text()).toContain('下次同步')
    expect(wrapper.text()).toContain('18:00:00')

    const realtimeStatus = wrapper.findComponent({ name: 'RealtimeStatusCard' })
    expect(realtimeStatus.props('liveLabel')).toBe('实时推送')
    expect(realtimeStatus.props('standbyLabel')).toBe('定时刷新')

    const buttons = wrapper.findAll('button')
    await buttons[0].trigger('click')
    await buttons[1].trigger('click')

    expect(wrapper.emitted('toggle-auto-refresh')).toHaveLength(1)
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })

  it('renders market summary metrics', () => {
    const wrapper = shallowMount(MarketSummaryStrip, {
      props: {
        marketCount: 4,
        upCount: 3,
        downCount: 1,
        totalVolume: 1234567
      }
    })

    expect(wrapper.text()).toContain('监控币种')
    expect(wrapper.text()).toContain('4')
    expect(wrapper.text()).toContain('上涨')
    expect(wrapper.text()).toContain('下跌')
  })

  it('renders source compare metrics and emits symbol/refresh updates', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, {
      global,
      props: {
        symbol: 'BTC-USDT',
        symbolOptions: ['BTC-USDT', 'ETH-USDT'],
        stats: {
          fusedPrice: 100.12,
          spread: 0.2,
          spreadPercent: 0.18,
          confidence: 0.95
        },
        rows: [
          {
            source: 'okx',
            sourceLabel: 'OKX',
            price: 100.1,
            weight: 0.4,
            diff: -0.02,
            diffPct: -0.02,
            connected: true,
            activeSymbols: 2
          }
        ],
        selectedSources: ['okx', 'binance'],
        sourceOptions: ['okx', 'binance', 'bybit'],
        sourceHealth: {
          status: 'HEALTHY',
          selectedSourceCoverage: 1,
          connectedSources: ['okx', 'binance'],
          connectivity: {
            okx: { connected: true, activeSymbols: 2 },
            binance: { connected: true, activeSymbols: 2 }
          }
        },
        displayTimestamp: '2026-05-02 18:00:00'
      }
    })

    expect(wrapper.text()).toContain('多源价格对比')
    expect(wrapper.text()).toContain('Sources Healthy')
    expect(wrapper.text()).toContain('100.12')
    expect(wrapper.text()).toContain('95.0%')

    wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'ETH-USDT')
    await wrapper.find('button').trigger('click')

    expect(wrapper.emitted('update:symbol')?.[0]).toEqual(['ETH-USDT'])
    expect(wrapper.emitted('refresh')).toHaveLength(1)
  })
})
