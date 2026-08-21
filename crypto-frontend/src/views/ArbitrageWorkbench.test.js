import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import ArbitrageWorkbench from '@/features/arbitrage/ArbitrageWorkbenchWorkspace.vue'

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
  template: '<div><slot name="header" /><slot name="meta" /><slot /></div>'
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
        sourceBreakdown: {
          independentJobCount: 1,
          mainlineAlertCount: 1,
          rawEventCount: 2,
          uniqueOpportunityCount: 1,
          independentJobEnabled: true,
          mainlineAlertEnabled: true
        },
        topSymbols: [{ symbol: 'BTC-USDT', alert_count: 8, max_spread_pct: 0.82 }],
        topRoutes: [
          {
            route: 'OKX -> Binance',
            low_exchange: 'OKX',
            high_exchange: 'Binance',
            avg_spread_pct: 0.36,
            max_spread_pct: 0.82
          }
        ],
        items: [
          {
            symbol: 'BTC-USDT',
            route: 'OKX -> Binance',
            spread_pct: 0.82,
            detected_at: 1713600000000
          }
        ]
      }
    })

    const wrapper = shallowMount(ArbitrageWorkbench, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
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

    const realtimeStatus = wrapper.findComponent({ name: 'RealtimeStatusCard' })
    expect(realtimeStatus.exists()).toBe(true)
    expect(realtimeStatus.attributes('class')).toContain('realtime-link-card')
    expect(realtimeStatus.props('active')).toBe(true)
    expect(realtimeStatus.props('connected')).toBe(true)

    expect(wrapper.text()).toContain('24h 唯一机会')
    expect(wrapper.text()).toContain('平均净价差')
    expect(wrapper.text()).toContain('套利频率')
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
    expect(wrapper.vm.items[0].source_type).toBe('independent_job')
    expect(wrapper.vm.items[0].spread_pct).toBeCloseTo(0.42)

    websocketState.handlers.get('arbitrage')?.({
      symbol: 'SOL-USDT',
      detectedAt: 1713602000000,
      lowExchange: 'OKX',
      highExchange: 'Binance',
      spreadPct: 0.0082,
      sourceType: 'mainline_alert',
      sourceLabel: '主链实时套利预警'
    })

    await flushPromises()
    expect(wrapper.vm.items[0].source_type).toBe('mainline_alert')
    expect(wrapper.vm.items[0].spread_pct).toBeCloseTo(0.82)

    websocketState.handlers.get('arbitrage')?.({
      symbol: 'BNB-USDT',
      detected_at: 1713603000000,
      low_exchange: 'OKX',
      high_exchange: 'Bybit',
      spread_pct: 1.23,
      source_type: 'rest_shape'
    })

    await flushPromises()
    expect(wrapper.vm.items[0].source_type).toBe('rest_shape')
    expect(wrapper.vm.items[0].spread_pct).toBeCloseTo(1.23)
    expect(wrapper.text()).toContain('最近实时事件')

    websocketState.handlers.get('disconnect')?.()
    await flushPromises()
    expect(realtimeStatus.props('active')).toBe(false)
    expect(realtimeStatus.props('connected')).toBe(true)
  })
})
