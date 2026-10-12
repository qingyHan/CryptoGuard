import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { useMarketStore } from '@/stores'
import { getKlineData } from '@/api/market'
import { getModelSignals } from '@/api/analysis'
import { useAnalysisWorkbench } from './useAnalysisWorkbench'

vi.mock('@/api/analysis', () =>
  Object.fromEntries(
    [
      'getComprehensiveReport',
      'getCorrelationAnalysis',
      'getQualityReport',
      'getPipelineStatus',
      'getBacktestAttribution',
      'getModelSignals',
      'getModelDrift',
      'getModelOutcomes',
      'getModelOutcomeScorecard',
      'getModelGovernance',
      'getTimeframeConfluence',
      'getRiskDecision',
      'getOnChainExchangeFlow'
    ].map((name) => [name, vi.fn().mockResolvedValue({})])
  )
)
vi.mock('@/api/cognition', () => ({ getKpiReport: vi.fn().mockResolvedValue({}) }))
vi.mock('@/api/market', () => ({ getKlineData: vi.fn() }))

const deferred = () => {
  let resolve
  const promise = new Promise((done) => {
    resolve = done
  })
  return { promise, resolve }
}
let wrapper
let state
const start = () => {
  const pinia = createPinia()
  setActivePinia(pinia)
  useMarketStore().symbols = ['BTC-USDT']
  wrapper = mount(
    defineComponent({
      setup() {
        state = useAnalysisWorkbench()
        return () => null
      }
    }),
    { global: { plugins: [pinia] } }
  )
}

describe('analysis comparison lifecycle', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.mocked(getKlineData).mockReset()
  })
  afterEach(() => {
    wrapper?.unmount()
    vi.useRealTimers()
  })

  it('does not restore a cleared selection when an earlier request finishes', async () => {
    const old = deferred()
    vi.mocked(getKlineData).mockReturnValue(old.promise)
    start()
    await flushPromises()
    state.selectedCompareSymbols.value = []
    await nextTick()
    old.resolve({ data: [{ close: 100 }] })
    await flushPromises()
    expect(state.priceCompareData.value).toEqual({})
    expect(state.priceCompareErrors.value).toEqual({})
  })

  it('uses the shared permission state instead of rendering restricted rows', async () => {
    vi.mocked(getKlineData).mockResolvedValue({
      data: [{ close: 100 }],
      dataState: { state: 'permission-denied', data: null, errorCode: 'forbidden' }
    })
    start()
    await flushPromises()
    expect(state.priceCompareData.value).toEqual({ 'BTC-USDT': [] })
    expect(state.priceCompareErrors.value).toEqual({ 'BTC-USDT': 'forbidden' })
  })

  it('retains bare-array model payloads for legacy compatible API responses', async () => {
    vi.mocked(getModelSignals).mockResolvedValueOnce([{ signal: 'BUY' }])
    start()
    await flushPromises()
    expect(state.modelSignals.value).toEqual([{ signal: 'BUY' }])
  })

  it('keeps the newer symbol result when the older batch resolves last', async () => {
    const old = deferred()
    const latest = deferred()
    vi.mocked(getKlineData).mockReturnValueOnce(old.promise).mockReturnValueOnce(latest.promise)
    start()
    await flushPromises()
    state.selectedCompareSymbols.value = ['ETH-USDT']
    await nextTick()
    latest.resolve({ data: [{ close: 200 }] })
    await flushPromises()
    old.resolve({ data: [{ close: 100 }] })
    await flushPromises()
    expect(state.priceCompareData.value).toEqual({ 'ETH-USDT': [{ close: 200 }] })
  })

  it('does not start polling after unmounting during the initial request', async () => {
    const old = deferred()
    vi.mocked(getKlineData).mockReturnValue(old.promise)
    start()
    await flushPromises()
    wrapper.unmount()
    old.resolve({ data: [] })
    await flushPromises()
    expect(vi.getTimerCount()).toBe(0)
    expect(state.priceCompareData.value).toEqual({})
  })
})
