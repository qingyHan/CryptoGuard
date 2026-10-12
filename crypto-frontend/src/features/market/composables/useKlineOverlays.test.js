import { describe, it, expect, beforeEach, vi } from 'vitest'
import { effectScope } from 'vue'

// 使用 vi.hoisted 确保 mock 在 import 阶段已经准备好
const analysisApi = vi.hoisted(() => ({
  getModelSignals: vi.fn(),
  getSupportResistanceLevels: vi.fn()
}))

vi.mock('@/api/analysis', () => analysisApi)

// 真实 datetime parser — useKlineOverlays.js 依赖它把 ISO 字符串转 Date
import { useKlineOverlays } from './useKlineOverlays'

const fixedSnapshot = () => {
  // 5 根 1m K线，open_time 间隔 60s
  const baseMs = Date.parse('2026-05-17T10:00:00Z')
  const openTimes = [0, 60_000, 120_000, 180_000, 240_000].map((o) => baseMs + o)
  const times = openTimes.map((ms) => new Date(ms).toISOString())
  // [open, close, low, high]
  const candlesticks = [
    [100, 101, 99, 102],
    [101, 102, 100, 103],
    [102, 100, 99, 102],
    [100, 99, 98, 101],
    [99, 100, 97, 100]
  ]
  return { times, openTimes, candlesticks }
}

describe('useKlineOverlays', () => {
  let symbolRef
  let timeframeRef
  let appliedOverlay
  let snapshot

  beforeEach(() => {
    analysisApi.getModelSignals.mockReset()
    analysisApi.getSupportResistanceLevels.mockReset()
    if (typeof window !== 'undefined' && window.sessionStorage) {
      window.sessionStorage.clear()
    }
    snapshot = fixedSnapshot()
    appliedOverlay = null
    symbolRef = { value: 'BTC-USDT' }
    timeframeRef = { value: '1m' }
  })

  const createComposable = () =>
    useKlineOverlays({
      symbol: symbolRef,
      timeframe: timeframeRef,
      getKlineSnapshot: () => snapshot,
      getChartColors: () => ({
        'color-up': 'theme-up',
        'color-down': 'theme-down',
        'color-success-hover': 'theme-support',
        'color-warning': 'theme-warning',
        'color-cognition': 'theme-pivot',
        'color-bg-elevated': 'theme-surface'
      }),
      applyOverlays: (overlay) => {
        appliedOverlay = overlay
      }
    })

  it('does not forward a late overlay after its component scope stops', async () => {
    let finish
    analysisApi.getModelSignals.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    analysisApi.getSupportResistanceLevels.mockResolvedValue({})
    const scope = effectScope()
    const overlay = scope.run(createComposable)
    const pending = overlay.fetchOverlays()
    scope.stop()
    finish({ items: [] })
    await pending
    expect(appliedOverlay).toBeNull()
    await overlay.fetchOverlays()
    expect(analysisApi.getModelSignals).toHaveBeenCalledTimes(1)
  })

  it('builds BUY/SELL markPoint at low/high anchors when signal aligns with kline', async () => {
    analysisApi.getModelSignals.mockResolvedValue({
      items: [
        { ts: snapshot.times[1], signal: 'BUY', model_name: 'dl-v1', score: 0.78 },
        { ts: snapshot.times[3], signal: 'SELL', model_name: 'dl-v1', score: 0.22 }
      ]
    })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({})

    const overlay = createComposable()
    await overlay.fetchOverlays()

    expect(appliedOverlay).not.toBeNull()
    expect(appliedOverlay.markPoint.data).toHaveLength(2)
    const [buy, sell] = appliedOverlay.markPoint.data
    // BUY 落在 low (idx=1, low=100)
    expect(buy.value).toBe('BUY')
    expect(buy.coord[1]).toBe(100)
    expect(buy.itemStyle).toMatchObject({ color: 'theme-up', borderColor: 'theme-surface' })
    // SELL 落在 high (idx=3, high=101)
    expect(sell.value).toBe('SELL')
    expect(sell.coord[1]).toBe(101)
    expect(sell.itemStyle.color).toBe('theme-down')
    expect(overlay.signalCount.value).toBe(2)
  })

  it('drops signals whose timestamp falls outside the rendered kline window', async () => {
    analysisApi.getModelSignals.mockResolvedValue({
      items: [
        // 早于第一根 K 线 1 小时 — 应当被忽略
        { ts: '2026-05-17T08:00:00Z', signal: 'BUY' },
        { ts: snapshot.times[2], signal: 'SELL' }
      ]
    })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({})

    const overlay = createComposable()
    await overlay.fetchOverlays()

    expect(appliedOverlay.markPoint.data).toHaveLength(1)
    expect(appliedOverlay.markPoint.data[0].value).toBe('SELL')
    expect(overlay.signalCount.value).toBe(1)
  })

  it('accepts API timestamp aliases and excludes HOLD rows from the signal count', async () => {
    analysisApi.getModelSignals.mockResolvedValue({
      data: {
        items: [
          { signal_ts: snapshot.times[1], signal: 'BUY' },
          { ts: snapshot.times[2], signal: 'HOLD' }
        ]
      }
    })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({ data: {} })

    const overlay = createComposable()
    await overlay.fetchOverlays()

    expect(overlay.signalCount.value).toBe(1)
    expect(appliedOverlay.markPoint.data).toHaveLength(1)
    expect(appliedOverlay.markPoint.data[0].value).toBe('BUY')
  })

  it('requests levels at the same scale as the selected kline timeframe', async () => {
    analysisApi.getModelSignals.mockResolvedValue({ items: [] })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({ data: {} })

    const overlay = createComposable()
    await overlay.fetchOverlays()
    expect(analysisApi.getSupportResistanceLevels).toHaveBeenCalledWith('BTC-USDT', 2)

    timeframeRef.value = '1h'
    await overlay.fetchOverlays()
    expect(analysisApi.getSupportResistanceLevels).toHaveBeenLastCalledWith('BTC-USDT', 120)
  })

  it('emits markLine for support/resistance levels', async () => {
    analysisApi.getModelSignals.mockResolvedValue({ items: [] })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({
      data: {
        support: 95,
        support2: 90,
        resistance: 105,
        resistance2: 110,
        pivotPoint: 100
      }
    })

    const overlay = createComposable()
    await overlay.fetchOverlays()

    expect(appliedOverlay.markLine.data).toHaveLength(5)
    const yValues = appliedOverlay.markLine.data.map((d) => d.yAxis)
    expect(yValues).toEqual([110, 105, 100, 95, 90])
    expect(appliedOverlay.markLine.data.map((item) => item.lineStyle.color)).toEqual([
      'theme-down',
      'theme-warning',
      'theme-pivot',
      'theme-up',
      'theme-support'
    ])
    expect(overlay.hasLevels.value).toBe(true)
  })

  it('toggling showSignals to false clears markPoint without losing data', async () => {
    analysisApi.getModelSignals.mockResolvedValue({
      items: [{ ts: snapshot.times[1], signal: 'BUY' }]
    })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({})

    const overlay = createComposable()
    await overlay.fetchOverlays()
    expect(appliedOverlay.markPoint.data).toHaveLength(1)

    overlay.showSignals.value = false
    // watcher 应该已经触发 applyAndForward
    expect(appliedOverlay.markPoint.data).toHaveLength(0)
    // 信号本身仍保留，再次开启时无需重新拉取
    expect(overlay.signalCount.value).toBe(1)

    overlay.showSignals.value = true
    expect(appliedOverlay.markPoint.data).toHaveLength(1)
  })

  it('persists toggle state in sessionStorage across composable instances', async () => {
    analysisApi.getModelSignals.mockResolvedValue({ items: [] })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({})

    const overlay1 = createComposable()
    overlay1.showSignals.value = false
    overlay1.showLevels.value = false

    // 新实例应当读到 sessionStorage 中的 false
    appliedOverlay = null
    const overlay2 = createComposable()
    expect(overlay2.showSignals.value).toBe(false)
    expect(overlay2.showLevels.value).toBe(false)
  })

  it('applies empty overlays when kline snapshot is empty', async () => {
    snapshot = { times: [], openTimes: [], candlesticks: [] }
    analysisApi.getModelSignals.mockResolvedValue({
      items: [{ ts: '2026-05-17T10:01:00Z', signal: 'BUY' }]
    })
    analysisApi.getSupportResistanceLevels.mockResolvedValue({
      data: { support: 95, resistance: 105 }
    })

    const overlay = createComposable()
    await overlay.fetchOverlays()

    expect(appliedOverlay.markPoint.data).toHaveLength(0)
    expect(appliedOverlay.markLine.data).toHaveLength(0)
  })

  it('ignores stale overlay responses after symbol changes', async () => {
    let resolveOldSignals
    let resolveOldLevels
    analysisApi.getModelSignals
      .mockImplementationOnce(() => new Promise((resolve) => (resolveOldSignals = resolve)))
      .mockResolvedValueOnce({ items: [{ ts: snapshot.times[2], signal: 'SELL' }] })
    analysisApi.getSupportResistanceLevels
      .mockImplementationOnce(() => new Promise((resolve) => (resolveOldLevels = resolve)))
      .mockResolvedValueOnce({ data: { support: 200 } })

    const overlay = createComposable()
    const oldRequest = overlay.fetchOverlays()
    symbolRef.value = 'ETH-USDT'
    const currentRequest = overlay.fetchOverlays()
    await currentRequest

    resolveOldSignals({ items: [{ ts: snapshot.times[1], signal: 'BUY' }] })
    resolveOldLevels({ data: { support: 90 } })
    await oldRequest

    expect(overlay.signalCount.value).toBe(1)
    expect(appliedOverlay.markPoint.data[0].value).toBe('SELL')
    expect(appliedOverlay.markLine.data[0].yAxis).toBe(200)
  })

  it('handles API failures gracefully without throwing', async () => {
    analysisApi.getModelSignals.mockRejectedValue(new Error('502'))
    analysisApi.getSupportResistanceLevels.mockRejectedValue(new Error('502'))

    const overlay = createComposable()
    await expect(overlay.fetchOverlays()).resolves.toBeUndefined()
    expect(overlay.signalCount.value).toBe(0)
    expect(overlay.hasLevels.value).toBe(false)
    expect(appliedOverlay.markPoint.data).toHaveLength(0)
    expect(appliedOverlay.markLine.data).toHaveLength(0)
  })
})
