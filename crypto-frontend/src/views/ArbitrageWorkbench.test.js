import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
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

const mounted = []
function mountWorkbench() {
  const wrapper = shallowMount(ArbitrageWorkbench, {
    global: {
      stubs: {
        PageShell: makeComponent('PageShell'),
        'el-table-column': makeStaticComponent('ElTableColumn')
      },
      directives: { loading: () => {} }
    }
  })
  mounted.push(wrapper)
  return wrapper
}

function deferred() {
  let resolve
  let reject
  const promise = new Promise((ok, fail) => {
    resolve = ok
    reject = fail
  })
  return { promise, resolve, reject }
}

afterEach(() => {
  mounted.splice(0).forEach((wrapper) => wrapper.unmount())
})

describe('ArbitrageWorkbench', () => {
  it('uses the selected-window sample count for frequency, not the last-24h subset', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
      items: [],
      summary: { total_alerts: 72, alerts_last_24h: 12 }
    })
    const wrapper = mountWorkbench()
    await flushPromises()
    wrapper.vm.queryForm.recentHours = 72
    await wrapper.vm.handleQuery()
    expect(wrapper.vm.formatFrequency).toBe('1.0 次/h')
    for (const total_alerts of [undefined, null, false, -1, 1.5]) {
      arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
        items: [],
        summary: { total_alerts, alerts_last_24h: 12 }
      })
      await wrapper.vm.refreshData()
      expect(wrapper.vm.formatFrequency).toBe('—')
    }
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
      items: [],
      summary: { total_alerts: 0 }
    })
    await wrapper.vm.refreshData()
    expect(wrapper.vm.formatFrequency).toBe('0.0 次/天')
  })

  it('rejects live spreads without a finite value while preserving real zero and units', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({ items: [] })
    const wrapper = mountWorkbench()
    await flushPromises()
    const emit = websocketState.handlers.get('arbitrage')
    for (const spreadPct of [undefined, null, '', ' ', false, [], Infinity, 1e308]) {
      emit({ symbol: 'BTC-USDT', spreadPct })
      expect(wrapper.vm.items).toEqual([])
    }
    emit({ symbol: 'BTC-USDT', spreadPct: 0, highPrice: 0, lowPrice: null, detectedAt: 1 })
    expect(wrapper.vm.items[0]).toMatchObject({ spread_pct: 0, high_price: 0, low_price: null })
    emit({ symbol: 'BTC-USDT', spreadPct: 0.005, detectedAt: 2 })
    expect(wrapper.vm.items[0].spread_pct).toBe(0.5)
    emit({ symbol: 'BTC-USDT', spread_pct: 0.25, spreadPct: 0.005, detectedAt: 3 })
    expect(wrapper.vm.items[0].spread_pct).toBe(0.25)
  })

  it('excludes missing net spreads from averages and keeps unknown values distinct from zero', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
      items: [{ net_spread_pct: 0.4 }, { net_spread_pct: 0 }, {}]
    })
    const wrapper = mountWorkbench()
    await flushPromises()
    expect(wrapper.vm.netProfitPct).toBe(0.2)
    expect(wrapper.vm.getNetProfitClass({})).toBe('')
    expect(wrapper.vm.sortByNetProfit({}, { net_spread_pct: -1 })).toBe(-1)
    expect(wrapper.vm.sortByNetProfit({}, {})).toBe(0)
    expect(wrapper.vm.formatPercent(null)).toBe('—')
    expect(wrapper.vm.formatPercent(0)).toBe('0.00%')
    expect(wrapper.vm.formatPrice(false)).toBe('—')
    expect(wrapper.vm.formatPrice(0)).toBe('0.00')
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({ items: [{}] })
    await wrapper.vm.refreshData()
    expect(wrapper.vm.netProfitPct).toBeNull()
    expect(wrapper.vm.netProfitClass).toBe('')
  })

  it('keeps draft edits out of refresh requests, labels and live filtering until submitted', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({
      items: [],
      summary: { total_alerts: 24 }
    })
    const wrapper = mountWorkbench()
    await flushPromises()
    wrapper.vm.queryForm.symbol = 'ETH-USDT'
    wrapper.vm.queryForm.exchange = 'OKX'
    wrapper.vm.queryForm.recentHours = 72
    wrapper.vm.queryForm.minSpreadPct = 5
    expect(wrapper.vm.hasFilters).toBe(false)
    expect(wrapper.vm.formatFrequency).toBe('1.0 次/h')
    await wrapper.vm.refreshData()
    expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenLastCalledWith({
      recentHours: 24,
      limit: 120
    })
    websocketState.handlers.get('arbitrage')({
      symbol: 'BTC-USDT',
      lowExchange: 'Bybit',
      highExchange: 'Binance',
      spreadPct: 0.01
    })
    expect(wrapper.vm.items).toHaveLength(1)
    await wrapper.vm.handleQuery()
    expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenLastCalledWith({
      symbol: 'ETH-USDT',
      exchange: 'OKX',
      recentHours: 72,
      minSpreadPct: 5,
      limit: 120
    })
    expect(wrapper.vm.hasFilters).toBe(true)
    websocketState.handlers.get('arbitrage')({ symbol: 'BTC-USDT', spreadPct: 0.1 })
    expect(wrapper.vm.items).toEqual([])
  })

  it('a shortcut changes only the applied filter, without submitting unrelated draft edits', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValue({ items: [] })
    const wrapper = mountWorkbench()
    await flushPromises()
    wrapper.vm.queryForm.exchange = 'OKX'
    wrapper.vm.queryForm.recentHours = 72
    await wrapper.vm.selectTopSymbol('ETH-USDT')
    expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenLastCalledWith({
      symbol: 'ETH-USDT',
      recentHours: 24,
      limit: 120
    })
    wrapper.vm.queryForm.exchange = 'Bybit'
    await wrapper.vm.clearFilter('symbol')
    expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenLastCalledWith({
      recentHours: 24,
      limit: 120
    })
  })
  it.each([
    ['symbol', 'ETH-USDT'],
    ['exchange', 'OKX'],
    ['recentHours', 72],
    ['minSpreadPct', 1]
  ])('removes the previous query snapshot before loading a new %s filter', async (field, value) => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({
      items: [{ symbol: 'BTC-USDT' }],
      summary: { total_alerts: 10 },
      topRoutes: [{ route: 'old' }],
      topSymbols: [{ symbol: 'BTC-USDT' }]
    })
    const wrapper = mountWorkbench()
    await flushPromises()
    const pending = deferred()
    arbitrageApi.getArbitrageOpportunities.mockReturnValueOnce(pending.promise)
    wrapper.vm.queryForm[field] = value
    const refresh = wrapper.vm.loadData()
    expect(wrapper.vm.items).toEqual([])
    expect(wrapper.vm.summary).toEqual({})
    expect(wrapper.vm.topRoutes).toEqual([])
    expect(wrapper.vm.topSymbols).toEqual([])
    pending.reject(new Error('offline'))
    await refresh
    expect(wrapper.vm.arbitrageDataState.state).toBe('error')
    expect(wrapper.vm.arbitrageDataState.updatedAt).toBeNull()
  })

  it.each([{ items: [] }, { items: [{ symbol: 'BTC-USDT' }] }])(
    'marks a retained same-query snapshot stale, including empty snapshots: %j',
    async ({ items }) => {
      arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({ items })
      const wrapper = mountWorkbench()
      await flushPromises()
      const updatedAt = wrapper.vm.arbitrageDataState.updatedAt
      expect(updatedAt).toEqual(expect.any(Number))
      arbitrageApi.getArbitrageOpportunities.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadData()
      expect(wrapper.vm.arbitrageDataState).toMatchObject({
        state: 'stale',
        data: items,
        updatedAt,
        isStale: true,
        retryable: true
      })
      websocketState.handlers.get('arbitrage')({
        symbol: 'BTC-USDT',
        spreadPct: 0.01,
        detectedAt: 123
      })
      expect(wrapper.vm.arbitrageDataState.state).toBe('stale')
      expect(wrapper.vm.arbitrageDataState.updatedAt).toBe(updatedAt)
      arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({ items: [] })
      await wrapper.vm.loadData()
      expect(wrapper.vm.arbitrageDataState).toMatchObject({
        state: 'empty',
        isStale: false,
        errorCode: null
      })
    }
  )
  it('pauses automatic refresh while denied and resumes after manual recovery', async () => {
    let tick
    const timer = vi.spyOn(window, 'setInterval').mockImplementation((callback) => {
      tick = callback
      return 1
    })
    try {
      arbitrageApi.getArbitrageOpportunities.mockRejectedValueOnce({ status: 403 })
      const wrapper = mountWorkbench()
      await flushPromises()
      tick()
      await flushPromises()
      expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenCalledOnce()
      arbitrageApi.getArbitrageOpportunities.mockResolvedValue({ items: [] })
      await wrapper.vm.loadData()
      tick()
      await flushPromises()
      expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenCalledTimes(3)
    } finally {
      timer.mockRestore()
    }
  })

  it('does not revive old snapshot data after a newer request denies access', async () => {
    const old = deferred()
    arbitrageApi.getArbitrageOpportunities.mockReturnValueOnce(old.promise)
    const wrapper = mountWorkbench()
    arbitrageApi.getArbitrageOpportunities.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadData()
    old.resolve({ items: [{ symbol: 'OLD' }], summary: { total_alerts: 1 } })
    await flushPromises()
    expect(wrapper.vm.arbitrageDataState.state).toBe('permission-denied')
    expect(wrapper.vm.items).toEqual([])
    expect(wrapper.vm.summary).toEqual({})
  })
  it.each([
    { status: 401 },
    { status: 403 },
    { response: { status: 401 } },
    { response: { status: 403 } }
  ])(
    'clears restricted state, ignores live events and recovers only on a successful read: %j',
    async (error) => {
      arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({
        summary: { total_alerts: 10 },
        items: [{ symbol: 'BTC-USDT' }],
        topSymbols: [{ symbol: 'BTC-USDT' }],
        topRoutes: [{ route: 'OKX -> Bybit' }],
        sourceBreakdown: { independentJobCount: 10 }
      })
      const wrapper = mountWorkbench()
      await flushPromises()
      arbitrageApi.getArbitrageOpportunities.mockRejectedValueOnce(error)
      await wrapper.vm.loadData()
      expect(wrapper.vm.arbitrageDataState.state).toBe('permission-denied')
      expect(wrapper.vm.arbitrageDataState.data).toBeNull()
      expect(wrapper.vm.arbitrageDataState.retryable).toBe(false)
      for (const field of ['items', 'topSymbols', 'topRoutes'])
        expect(wrapper.vm[field]).toEqual([])
      expect(wrapper.vm.summary).toEqual({})
      expect(wrapper.vm.sourceBreakdown).toEqual({})
      expect(wrapper.find('.stats-bar').exists()).toBe(false)
      expect(wrapper.find('.table-card').exists()).toBe(false)
      const emit = websocketState.handlers.get('arbitrage')
      emit({ symbol: 'BTC-USDT', spreadPct: 0.01, detectedAt: 123 })
      expect(wrapper.vm.items).toEqual([])
      expect(wrapper.vm.liveEventAt).toBe(0)
      arbitrageApi.getArbitrageOpportunities.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.loadData()
      expect(wrapper.vm.arbitrageDataState.state).toBe('permission-denied')
      arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({ items: [] })
      await wrapper.vm.loadData()
      expect(wrapper.vm.arbitrageDataState.state).toBe('empty')
      emit({ symbol: 'BTC-USDT', spreadPct: 0.01, detectedAt: 124 })
      expect(wrapper.vm.items).toHaveLength(1)
    }
  )

  it('does not allow retained callbacks to restart requests or mutate live state after unmount', async () => {
    arbitrageApi.getArbitrageOpportunities.mockResolvedValueOnce({ items: [] })
    const wrapper = mountWorkbench()
    await flushPromises()
    const emit = websocketState.handlers.get('arbitrage')
    const state = wrapper.vm
    wrapper.unmount()
    await state.loadData()
    emit({ symbol: 'BTC-USDT', spreadPct: 0.01 })
    expect(arbitrageApi.getArbitrageOpportunities).toHaveBeenCalledOnce()
    expect(state.items).toEqual([])
  })
  beforeEach(() => {
    arbitrageApi.getArbitrageOpportunities.mockReset()
    websocketState.handlers.clear()
    websocketState.connected = true
  })

  it.each(['resolve', 'reject'])(
    'ignores obsolete refresh %s without ending the latest loading state',
    async (outcome) => {
      const old = deferred()
      const latest = deferred()
      arbitrageApi.getArbitrageOpportunities
        .mockReturnValueOnce(old.promise)
        .mockReturnValueOnce(latest.promise)
      const wrapper = mountWorkbench()
      const refresh = wrapper.vm.loadData()
      if (outcome === 'resolve') old.resolve({ data: { items: [{ symbol: 'OLD' }] } })
      else old.reject(new Error('obsolete failure'))
      await flushPromises()
      expect(wrapper.vm.loading).toBe(true)
      expect(wrapper.vm.loadError).toBe('')
      expect(wrapper.vm.items).toEqual([])
      latest.resolve({ data: { items: [{ symbol: 'LATEST' }] } })
      await refresh
      expect(wrapper.vm.loading).toBe(false)
      expect(wrapper.vm.items[0].symbol).toBe('LATEST')
    }
  )

  it('retains and deduplicates live events received while the REST snapshot is pending', async () => {
    const snapshot = deferred()
    arbitrageApi.getArbitrageOpportunities.mockReturnValue(snapshot.promise)
    const wrapper = mountWorkbench()
    const event = {
      symbol: 'BTC-USDT',
      lowExchange: 'OKX',
      highExchange: 'Bybit',
      detectedAt: 123,
      spreadPct: 0.01
    }
    websocketState.handlers.get('arbitrage')(event)
    websocketState.handlers.get('arbitrage')({ ...event, spreadPct: 0.02 })
    snapshot.resolve({
      data: {
        items: [{ symbol: 'BTC-USDT', route: 'OKX -> Bybit', detected_at: 123, spread_pct: 0.5 }]
      }
    })
    await flushPromises()
    expect(wrapper.vm.items).toHaveLength(1)
    expect(wrapper.vm.items[0].spread_pct).toBe(2)
  })

  it('applies exchange filters to snake_case events and discards buffered events on a new query', async () => {
    const old = deferred()
    const latest = deferred()
    arbitrageApi.getArbitrageOpportunities
      .mockReturnValueOnce(old.promise)
      .mockReturnValueOnce(old.promise)
      .mockReturnValueOnce(latest.promise)
    const wrapper = mountWorkbench()
    wrapper.vm.queryForm.exchange = 'OKX'
    wrapper.vm.handleQuery()
    const emit = websocketState.handlers.get('arbitrage')
    emit({
      symbol: 'BTC-USDT',
      low_exchange: 'OKX',
      high_exchange: 'Bybit',
      detected_at: 123,
      spread_pct: 1
    })
    expect(wrapper.vm.items).toHaveLength(1)
    emit({
      symbol: 'ETH-USDT',
      low_exchange: 'Binance',
      high_exchange: 'Bybit',
      detected_at: 124,
      spread_pct: 1
    })
    expect(wrapper.vm.items).toHaveLength(1)
    wrapper.vm.queryForm.symbol = 'SOL-USDT'
    const refresh = wrapper.vm.loadData()
    latest.resolve({ data: { items: [] } })
    await refresh
    old.resolve({ data: { items: [] } })
    await flushPromises()
    expect(wrapper.vm.items).toEqual([])
  })

  it('does not write a pending snapshot after unmount', async () => {
    const pending = deferred()
    arbitrageApi.getArbitrageOpportunities.mockReturnValue(pending.promise)
    const wrapper = mountWorkbench()
    const state = wrapper.vm
    wrapper.unmount()
    pending.resolve({ data: { items: [{ symbol: 'LATE' }] } })
    await flushPromises()
    expect(state.items).toEqual([])
    expect(websocketState.handlers.size).toBe(0)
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
    expect(realtimeStatus.exists()).toBe(false)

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
    expect(wrapper.vm.wsConnected).toBe(false)
    wrapper.unmount()
  })
})
