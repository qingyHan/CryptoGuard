import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import ArbitrageWorkbench from './ArbitrageWorkbench.vue'

const arbitrageApi = vi.hoisted(() => ({
  getArbitrageOpportunities: vi.fn()
}))

const websocketState = vi.hoisted(() => ({
  handlers: new Map(),
  connected: true
}))

vi.mock('@/api/arbitrage', () => arbitrageApi)
vi.mock('@/utils/websocket', () => ({
  getConnectionStatus: () => websocketState.connected,
  onWebSocketEvent: (event, callback) => {
    websocketState.handlers.set(event, callback)
  },
  offWebSocketEvent: (event) => {
    websocketState.handlers.delete(event)
  }
}))

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot /></div>'
})

const makeStaticComponent = (name) => ({
  name,
  template: '<div></div>'
})

describe('ArbitrageWorkbench', () => {
  beforeEach(() => {
    arbitrageApi.getArbitrageOpportunities.mockReset()
    websocketState.handlers.clear()
    websocketState.connected = true
  })

  it('renders summary and merges live arbitrage events', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
      data: {
        summary: {
          total_alerts: 12,
          avg_spread_pct: 0.36,
          max_spread_pct: 0.82,
          active_symbols: 3,
          latest_detected_at: 1713600000000
        },
        topSymbols: [{ symbol: 'BTC-USDT', alert_count: 8, max_spread_pct: 0.82 }],
        topRoutes: [{ route: 'OKX -> Binance', low_exchange: 'OKX', high_exchange: 'Binance', avg_spread_pct: 0.36, max_spread_pct: 0.82 }],
        items: [{ symbol: 'BTC-USDT', route: 'OKX -> Binance', spread_pct: 0.82, detected_at: 1713600000000 }]
      }
    })

    const wrapper = shallowMount(ArbitrageWorkbench, {
      global: {
        stubs: {
          'el-row': makeComponent('ElRow'),
          'el-col': makeComponent('ElCol'),
          'el-card': makeComponent('ElCard'),
          'el-form': makeComponent('ElForm'),
          'el-form-item': makeComponent('ElFormItem'),
          'el-select': makeComponent('ElSelect'),
          'el-option': makeComponent('ElOption'),
          'el-input-number': makeComponent('ElInputNumber'),
          'el-button': makeComponent('ElButton'),
          'el-tag': makeComponent('ElTag'),
          'el-table': makeComponent('ElTable'),
          'el-table-column': makeStaticComponent('ElTableColumn'),
          SymbolSelector: makeComponent('SymbolSelector')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('24h 套利机会')
    expect(wrapper.text()).toContain('平均价差')
    expect(wrapper.text()).toContain('OKX -> Binance')

    websocketState.handlers.get('arbitrage')?.({
      symbol: 'ETH-USDT',
      detectedAt: 1713601000000,
      lowExchange: 'Bybit',
      highExchange: 'OKX',
      spreadPct: 0.0042,
      durationMs: 5000,
      exchangeCount: 3
    })

    await flushPromises()
    expect(wrapper.text()).toContain('最近实时事件')
  })
})
