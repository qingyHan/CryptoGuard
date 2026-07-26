import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import PaperTradingWorkspace from './PaperTradingWorkspace.vue'

const paperTradingApi = vi.hoisted(() => ({
  startPaperTradingAccount: vi.fn(),
  feedPaperTradingBar: vi.fn(),
  feedPaperTradingRealtimeBar: vi.fn()
}))

const cognitionApi = vi.hoisted(() => ({
  trackKpiEvent: vi.fn()
}))

vi.mock('@/api/paperTrading', () => paperTradingApi)
vi.mock('@/api/cognition', () => cognitionApi)

const makeComponent = (name) => ({
  name,
  template: '<div><slot name="header" /><slot /></div>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  BacktestResultPanel: {
    props: ['title', 'result', 'currentRunId'],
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
  beforeEach(() => {
    vi.clearAllMocks()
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

  it('separates realtime feed status from manual debug mode', async () => {
    const wrapper = shallowMount(PaperTradingWorkspace, { global: { stubs } })

    expect(wrapper.text()).toContain('实时喂数状态')
    expect(wrapper.text()).toContain('实时模式')
    expect(wrapper.text()).toContain('调试模式')
    expect(wrapper.text()).toContain('数据新鲜度')
    expect(wrapper.text()).toContain('信号来源')

    await wrapper.vm.startAccount()
    await flushPromises()
    await wrapper.vm.feedRealtimeBar()
    await flushPromises()

    expect(paperTradingApi.feedPaperTradingRealtimeBar).toHaveBeenCalledWith(
      'paper-1234567890',
      expect.objectContaining({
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
})
