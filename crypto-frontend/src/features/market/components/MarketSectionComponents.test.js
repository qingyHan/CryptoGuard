import { describe, expect, it } from 'vitest'
import { shallowMount } from '@vue/test-utils'
import MarketSourceCompareCard from './MarketSourceCompareCard.vue'
import MarketSummaryStrip from './MarketSummaryStrip.vue'
import MarketTickerGrid from './MarketTickerGrid.vue'
import MarketKlineChart from './MarketKlineChart.vue'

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

const CheckboxStub = {
  name: 'ElCheckbox',
  props: ['modelValue', 'disabled'],
  emits: ['update:modelValue', 'change'],
  template:
    '<label><input type="checkbox" :checked="modelValue" :disabled="disabled" @change="$emit(\'change\', $event.target.checked)" /><slot /></label>'
}

const global = {
  stubs: {
    'el-button': ButtonStub,
    'el-button-group': Passthrough,
    'el-card': Passthrough,
    'el-checkbox-button': Passthrough,
    'el-checkbox': CheckboxStub,
    'el-checkbox-group': Passthrough,
    'el-icon': Passthrough,
    'el-option': { template: '<option />' },
    'el-select': SelectStub,
    'el-table': Passthrough,
    'el-table-column': { template: '<div />' },
    'el-tag': Passthrough,
    'el-tooltip': Passthrough,
    'el-row': Passthrough,
    'el-col': Passthrough,
    LoadErrorPlaceholder: Passthrough,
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
  it('价格比较失败显示重试而非空表，恢复后显示指标', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, {
      global: {
        stubs: {
          ...global.stubs,
          LoadErrorPlaceholder: false,
          'el-result': {
            props: ['title', 'subTitle'],
            template: '<div>{{ title }} {{ subTitle }}<slot name="extra" /></div>'
          }
        }
      },
      props: {
        dataState: { state: 'error', retryable: true },
        stats: { fusedPrice: 100, connectedSourceCount: 0 }
      }
    })
    expect(wrapper.text()).toContain('多源价格比较暂不可用')
    expect(wrapper.find('.compare-metrics').exists()).toBe(false)
    expect(wrapper.find('.source-coverage').exists()).toBe(false)
    await wrapper
      .findAll('button')
      .find((button) => button.text() === '重新加载')
      .trigger('click')
    expect(wrapper.emitted('refresh')).toHaveLength(1)
    await wrapper.setProps({ dataState: { state: 'success' } })
    expect(wrapper.find('.compare-metrics').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('多源价格比较暂不可用')
    wrapper.unmount()
  })
  it('来源查询失败有可见反馈，恢复后移除提示', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, {
      global,
      props: { sourceHealth: { status: 'UNKNOWN', error: '来源连通状态获取失败，请刷新重试' } }
    })
    expect(wrapper.get('[role="status"]').text()).toContain('获取失败')
    await wrapper.setProps({ sourceHealth: { status: 'HEALTHY', error: '' } })
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('连通状态独立于价格，健康响应变化后立即恢复且不虚构数量', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, {
      global: {
        stubs: {
          ...global.stubs,
          'el-table': { props: ['data'], template: '<div><slot /></div>' },
          'el-table-column': {
            props: ['label'],
            template:
              '<div v-if="label === \'连通\'"><slot v-for="row in $parent.data" :row="row" /></div>'
          }
        }
      },
      props: { rows: [{ source: 'okx', available: true, connected: true, price: 100 }] }
    })
    expect(wrapper.text()).toContain('状态未知')
    await wrapper.setProps({
      sourceHealth: { connectivity: { okx: { connected: false } }, connectedSources: ['okx'] }
    })
    expect(wrapper.text()).toContain('离线')
    expect(wrapper.find('.source-dot').classes()).not.toContain('connected')
    await wrapper.setProps({
      sourceHealth: { connectivity: { okx: { connected: true, activeSymbols: 0 } } }
    })
    expect(wrapper.text()).toContain('在线 · 0 个')
    await wrapper.setProps({ sourceHealth: { connectivity: { okx: { connected: true } } } })
    expect(wrapper.text()).toContain('在线 · 数量未知')
    await wrapper.setProps({
      sourceHealth: { status: 'UNKNOWN', connectivity: { okx: { connected: false } } }
    })
    expect(wrapper.text()).toContain('状态未知')
    await wrapper.setProps({ sourceHealth: { connectivity: { okx: { connected: 'false' } } } })
    expect(wrapper.text()).toContain('状态未知')
    wrapper.unmount()
  })
  it('按实际报价生成路径标注，不把历史兜底称为融合价', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, { global })
    expect(wrapper.find('.compare-metrics .label').text()).toBe('报价（来源未知）')
    await wrapper.setProps({ stats: { fusedPrice: 100, quoteOrigin: 'HISTORICAL_KLINE' } })
    expect(wrapper.find('.compare-metrics .label').text()).toBe('历史 K 线价')
    await wrapper.setProps({ stats: { fusedPrice: 100, quoteOrigin: 'FUSED_SNAPSHOT' } })
    expect(wrapper.find('.compare-metrics .label').text()).toBe('融合快照价')
    wrapper.unmount()
  })
  it('缺失的融合指标不显示成零', () => {
    const wrapper = shallowMount(MarketSourceCompareCard, { global })
    expect(
      wrapper
        .findAll('.compare-metrics .value')
        .slice(0, 3)
        .map((node) => node.text())
    ).toEqual(['-', '-', '-'])
    expect(wrapper.find('.source-coverage').text()).not.toContain('0.0%')
    expect(wrapper.text()).toContain('默认因子不代表有效评分')
  })

  it('展示快照信任状态并支持过期后恢复', async () => {
    const wrapper = shallowMount(MarketSourceCompareCard, {
      global: {
        stubs: {
          ...global.stubs,
          'el-table': { props: ['data'], template: '<div><slot /></div>' },
          'el-table-column': {
            props: ['label'],
            template:
              '<div v-if="label === \'滚动信任（快照）\'"><slot v-for="row in $parent.data" :row="row" /></div>'
          }
        }
      },
      props: { rows: [{ source: 'okx' }] }
    })
    expect(wrapper.find('.trust-cell').text()).toContain('资格未知 · -')
    await wrapper.setProps({
      rows: [
        { source: 'okx', rollingTrust: { status: 'STALE', effectiveFactor: 1, evaluatedAt: 2000 } }
      ]
    })
    expect(wrapper.find('.trust-cell').text()).toContain('评估时已过期 · -')
    expect(wrapper.find('.trust-cell').text()).toContain('降级默认因子：1.000')
    await wrapper.setProps({
      rows: [
        {
          source: 'okx',
          rollingTrust: {
            status: 'CURRENT',
            score: 0,
            effectiveFactor: 0,
            windowEnd: 1000,
            evaluatedAt: 2000,
            maxAgeMs: 1000
          }
        }
      ]
    })
    expect(wrapper.find('.trust-cell').text()).toContain('快照时有效 · 0.000')
    expect(wrapper.find('.trust-cell').text()).not.toContain('降级默认因子')
    wrapper.unmount()
  })

  it('shows observed turnover and quote units without inventing a trend or missing change', async () => {
    const wrapper = shallowMount(MarketTickerGrid, {
      global,
      props: {
        items: [
          {
            symbol: 'ETH-BTC',
            lastPrice: 0.03,
            change24h: null,
            volume24h: 2,
            quoteVolume24h: 0.05
          }
        ]
      }
    })

    expect(wrapper.find('.current-price').text()).toContain('0.03 BTC')
    expect(wrapper.find('.price-change').text()).toBe('--')
    expect(wrapper.find('.market-card').classes()).toContain('flat-border')
    expect(wrapper.findAll('.stat-value').at(-1).text()).toBe('0.05')
    expect(wrapper.find('svg').exists()).toBe(false)
    await wrapper.find('.card-action').trigger('click')
    expect(wrapper.emitted('view-detail')).toEqual([['ETH-BTC']])
  })

  it('renders market summary metrics', () => {
    const wrapper = shallowMount(MarketSummaryStrip, {
      props: {
        marketCount: 4,
        upCount: 3,
        downCount: 1
      }
    })

    expect(wrapper.text()).toContain('监控币种')
    expect(wrapper.text()).toContain('4')
    expect(wrapper.text()).toContain('上涨')
    expect(wrapper.text()).toContain('下跌')
    expect(wrapper.text()).not.toContain('总成交量')
    expect(wrapper.findAll('.summary-item')).toHaveLength(3)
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

  it('keeps the signal toggle interactive when the current window has no signals', async () => {
    const wrapper = shallowMount(MarketKlineChart, {
      global,
      props: {
        symbol: 'BTC-USDT',
        signalCount: 0,
        hasLevels: false,
        showSignals: true,
        chartOption: { series: [] }
      }
    })

    const signalInput = wrapper.find('input[type="checkbox"]')
    expect(signalInput.attributes('disabled')).toBeUndefined()
    await signalInput.setValue(false)
    expect(wrapper.emitted('update:showSignals')).toEqual([[false]])
  })
})
