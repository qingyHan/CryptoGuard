import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PaperTradingWorkspace from './PaperTradingWorkspace.vue'

const paperTradingApi = vi.hoisted(() => ({
  startPaperTradingAccount: vi.fn(),
  getPaperTradingAccount: vi.fn(),
  feedPaperTradingBar: vi.fn(),
  feedPaperTradingRealtimeBar: vi.fn()
}))

const cognitionApi = vi.hoisted(() => ({
  trackKpiEvent: vi.fn()
}))

vi.mock('@/api/paperTrading', () => paperTradingApi)
vi.mock('vue-router', () => ({
  useRoute: vi.fn()
}))
vi.mock('@/api/cognition', () => cognitionApi)

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot /></div>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  BacktestResultPanel: {
    props: ['title', 'result', 'currentRunId', 'canContinueInPaperTrading'],
    template: '<div>{{ title }} {{ currentRunId }} {{ result?.totalReturn }}</div>'
  },
  SymbolSelector: makeComponent('SymbolSelector'),
  'el-card': makeComponent('ElCard'),
  'el-form': makeComponent('ElForm'),
  'el-form-item': makeComponent('ElFormItem'),
  'el-select': makeComponent('ElSelect'),
  'el-option': makeComponent('ElOption'),
  'el-input-number': makeComponent('ElInputNumber'),
  'el-segmented': makeComponent('ElSegmented'),
  'el-tag': makeComponent('ElTag'),
  'el-button': makeComponent('ElButton')
}

describe('PaperTradingWorkspace', () => {
  it.each(['feedRealtimeBar', 'submitBar'])(
    'ignores old account failures from %s',
    async (method) => {
      const errorToast = vi.spyOn(ElMessage, 'error').mockImplementation(() => {})
      const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
      await wrapper.vm.startAccount()
      let rejectFeed
      const api =
        method === 'submitBar'
          ? paperTradingApi.feedPaperTradingBar
          : paperTradingApi.feedPaperTradingRealtimeBar
      api.mockImplementationOnce(
        () =>
          new Promise((_, reject) => {
            rejectFeed = reject
          })
      )
      const pending = wrapper.vm[method]()
      paperTradingApi.startPaperTradingAccount.mockResolvedValueOnce({
        data: { accountId: 'new-account' }
      })
      await wrapper.vm.startAccount()
      rejectFeed(new Error('old account failure'))
      await pending
      expect(wrapper.vm.snapshot.accountId).toBe('new-account')
      expect(errorToast).not.toHaveBeenCalled()
      wrapper.unmount()
      errorToast.mockRestore()
    }
  )

  it('does not issue overlapping manual and realtime mutations', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await wrapper.vm.startAccount()
    let finish
    paperTradingApi.feedPaperTradingRealtimeBar.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const pending = wrapper.vm.feedRealtimeBar()
    await wrapper.vm.submitBar()
    expect(paperTradingApi.feedPaperTradingBar).not.toHaveBeenCalled()
    finish({ data: { accountId: wrapper.vm.accountId } })
    await pending
    await wrapper.vm.submitBar()
    expect(paperTradingApi.feedPaperTradingBar).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })
  beforeEach(() => {
    vi.clearAllMocks()
    useRoute.mockReturnValue({ query: {} })
    cognitionApi.trackKpiEvent.mockResolvedValue({ data: null })
    paperTradingApi.startPaperTradingAccount.mockResolvedValue({
      data: {
        accountId: 'paper-1234567890',
        advisoryOnly: true,
        result: { totalReturn: 0, finalCapital: 10000, trades: [] }
      }
    })
    paperTradingApi.feedPaperTradingBar.mockResolvedValue({
      data: {
        accountId: 'paper-1234567890',
        advisoryOnly: true,
        result: {
          totalReturn: 2.5,
          maxDrawdown: 0.8,
          winRate: 100,
          finalCapital: 10250,
          totalTrades: 1,
          trades: []
        }
      }
    })
    paperTradingApi.feedPaperTradingRealtimeBar.mockResolvedValue({
      data: {
        accountId: 'paper-1234567890',
        advisoryOnly: true,
        feedMode: 'REALTIME',
        interval: '1m',
        lastBarTimestamp: 1781858580000,
        dataFreshnessMs: 1200,
        signal: 'HOLD',
        signalSource: 'MODEL',
        dataSource: 'REALTIME_KLINE',
        result: {
          totalReturn: 1.2,
          maxDrawdown: 0.3,
          winRate: 0,
          finalCapital: 10120,
          totalTrades: 0,
          trades: []
        }
      }
    })
  })

  it('records the submitted signal even if the form changes before completion', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await wrapper.vm.startAccount()
    wrapper.vm.barForm.signal = 'BUY'
    let finish
    paperTradingApi.feedPaperTradingBar.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const pending = wrapper.vm.submitBar()
    wrapper.vm.barForm.signal = 'SELL'
    finish({ data: { accountId: wrapper.vm.accountId } })
    await pending
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith(
      expect.objectContaining({ extra: expect.objectContaining({ signal: 'BUY' }) })
    )
    wrapper.unmount()
  })

  it('exposes the account data state at the page boundary', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await flushPromises()

    const shell = wrapper.find('[data-state]')
    expect(shell.attributes('data-state')).toBe('empty')
    expect(shell.attributes('aria-busy')).toBe('false')
  })

  it('loads a source-created account from the route and discloses its backtest provenance', async () => {
    useRoute.mockReturnValue({ query: { accountId: 'paper-source-123' } })
    paperTradingApi.getPaperTradingAccount.mockResolvedValue({
      data: {
        accountId: 'paper-source-123',
        advisoryOnly: true,
        symbol: 'BTC-USDT',
        strategyType: 'MACD',
        interval: '5m',
        initialCash: 12000,
        sourceBacktestRunId: 'a'.repeat(32),
        sourceDataVersion: 'canonical-v1',
        sourceCodeVersion: 'build-123',
        result: { totalReturn: 0, finalCapital: 12000, trades: [] }
      }
    })

    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await flushPromises()

    expect(paperTradingApi.getPaperTradingAccount).toHaveBeenCalledWith('paper-source-123')
    expect(wrapper.vm.accountId).toBe('paper-source-123')
    expect(wrapper.vm.accountForm).toMatchObject({
      symbol: 'BTC-USDT',
      strategyType: 'MACD',
      interval: '5m',
      initialCash: 12000
    })
    expect(wrapper.text()).toContain('来源回测 aaaaaaaaaaaa')
    expect(wrapper.text()).toContain('数据版本 canonical-v1')
    expect(wrapper.text()).toContain('仅模拟；历史回测不代表未来表现；不会发送真实交易指令。')
  })

  it('starts a paper trading session and reuses backtest result presentation', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })

    expect(wrapper.text()).toContain('模拟盘会话')
    expect(wrapper.text()).toContain('模拟盘绩效')

    await wrapper.vm.startAccount()
    await flushPromises()

    expect(paperTradingApi.startPaperTradingAccount).toHaveBeenCalledWith(
      expect.objectContaining({
        symbol: 'BTC-USDT',
        strategyType: 'MANUAL'
      })
    )
    expect(wrapper.text()).toContain('paper-123456')

    wrapper.vm.barForm.signal = 'BUY'
    await wrapper.vm.submitBar()
    await flushPromises()

    expect(paperTradingApi.feedPaperTradingBar).toHaveBeenCalledWith(
      'paper-1234567890',
      expect.objectContaining({ signal: 'BUY', feedMode: 'MANUAL_DEBUG' })
    )
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        eventType: 'paper_trading_signal',
        alertId: null,
        symbol: 'BTC-USDT',
        latencyMs: expect.any(Number),
        extra: expect.objectContaining({
          source: 'paper-trading',
          accountId: 'paper-1234567890',
          feedMode: 'MANUAL_DEBUG',
          signal: 'BUY',
          signalSource: 'MANUAL',
          dataSource: 'MANUAL',
          interval: '1m',
          decisionTraceId: expect.stringMatching(
            /^paper:paper-1234567890:BTC-USDT:1m:\d+:MANUAL:BUY$/
          ),
          decisionTriggerTimestamp: expect.any(Number),
          resultTotalReturnPct: 2.5,
          resultMaxDrawdownPct: 0.8,
          resultWinRatePct: 100,
          resultTotalTrades: 1,
          resultFinalCapital: 10250
        })
      })
    )
    expect(wrapper.text()).toContain('2.5')
  })

  it('does not let a stale route account overwrite a manually started account', async () => {
    useRoute.mockReturnValue({ query: { accountId: 'paper-route-old' } })
    let resolveRoute
    paperTradingApi.getPaperTradingAccount.mockReturnValue(
      new Promise((resolve) => {
        resolveRoute = resolve
      })
    )
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    const routeRequest = wrapper.vm.loadAccountFromRoute()
    paperTradingApi.startPaperTradingAccount.mockResolvedValue({
      data: {
        accountId: 'paper-manual-new',
        symbol: 'ETH-USDT',
        strategyType: 'MANUAL',
        interval: '1m',
        initialCash: 5000
      }
    })
    wrapper.vm.accountForm.symbol = 'ETH-USDT'
    await wrapper.vm.startAccount()
    resolveRoute({ data: { accountId: 'paper-route-old', symbol: 'BTC-USDT' } })
    await routeRequest
    expect(wrapper.vm.accountId).toBe('paper-manual-new')
    expect(wrapper.vm.accountForm.symbol).toBe('ETH-USDT')
    expect(wrapper.vm.starting).toBe(false)
    wrapper.unmount()
  })

  it('separates realtime feed status from manual debug mode', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })

    expect(wrapper.text()).toContain('实时喂数状态')
    expect(wrapper.text()).toContain('实时模式')
    expect(wrapper.text()).toContain('调试模式')
    expect(wrapper.text()).toContain('数据新鲜度')
    expect(wrapper.text()).toContain('信号来源')

    await wrapper.vm.startAccount()
    await flushPromises()
    wrapper.vm.accountForm.symbol = 'ETH-USDT'
    wrapper.vm.accountForm.interval = '15m'
    await wrapper.vm.feedRealtimeBar()
    await flushPromises()

    expect(paperTradingApi.feedPaperTradingRealtimeBar).toHaveBeenCalledWith(
      'paper-1234567890',
      expect.objectContaining({
        // 活跃会话使用启动时快照，后续表单编辑只影响下一次启动。
        interval: '1m'
      })
    )
    expect(cognitionApi.trackKpiEvent).toHaveBeenCalledWith(
      expect.objectContaining({
        eventType: 'paper_trading_signal',
        alertId: null,
        symbol: 'BTC-USDT',
        latencyMs: expect.any(Number),
        extra: expect.objectContaining({
          source: 'paper-trading',
          accountId: 'paper-1234567890',
          feedMode: 'REALTIME',
          signal: 'HOLD',
          signalSource: 'MODEL',
          dataSource: 'REALTIME_KLINE',
          dataFreshnessMs: 1200,
          interval: '1m',
          decisionTraceId: 'paper:paper-1234567890:BTC-USDT:1m:1781858580000:MODEL:HOLD',
          decisionTriggerTimestamp: 1781858580000,
          resultTotalReturnPct: 1.2,
          resultMaxDrawdownPct: 0.3,
          resultWinRatePct: 0,
          resultTotalTrades: 0,
          resultFinalCapital: 10120
        })
      })
    )
    expect(wrapper.text()).toContain('MODEL')
    expect(wrapper.text()).toContain('REALTIME_KLINE')
  })

  it('preserves the last valid snapshot when a manual feed returns an invalid response', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await wrapper.vm.startAccount()
    await flushPromises()
    const previous = wrapper.vm.snapshot
    paperTradingApi.feedPaperTradingBar.mockResolvedValueOnce({ data: { result: {} } })

    await wrapper.vm.submitBar()

    expect(wrapper.vm.snapshot).toBe(previous)
    expect(cognitionApi.trackKpiEvent).not.toHaveBeenCalled()
  })

  it('preserves the last valid snapshot when a realtime feed returns an invalid response', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await wrapper.vm.startAccount()
    await flushPromises()
    const previous = wrapper.vm.snapshot
    paperTradingApi.feedPaperTradingRealtimeBar.mockResolvedValueOnce({ data: null })

    await wrapper.vm.feedRealtimeBar()

    expect(wrapper.vm.snapshot).toBe(previous)
    expect(cognitionApi.trackKpiEvent).not.toHaveBeenCalled()
  })

  it('does not write a late realtime feed after unmount', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })
    await wrapper.vm.startAccount()
    await flushPromises()
    let resolveFeed
    paperTradingApi.feedPaperTradingRealtimeBar.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveFeed = resolve
      })
    )
    const previous = wrapper.vm.snapshot
    const feedPromise = wrapper.vm.feedRealtimeBar()
    await flushPromises()
    wrapper.unmount()
    resolveFeed({ data: { ...previous, lastBarTimestamp: 'late' } })
    await feedPromise
    expect(wrapper.vm.snapshot).toBe(previous)
    expect(cognitionApi.trackKpiEvent).not.toHaveBeenCalled()
  })
})
