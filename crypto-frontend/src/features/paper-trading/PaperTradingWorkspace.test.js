import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import PaperTradingWorkspace from './PaperTradingWorkspace.vue'

const paperTradingApi = vi.hoisted(() => ({
  startPaperTradingAccount: vi.fn(),
  feedPaperTradingBar: vi.fn()
}))

vi.mock('@/api/paperTrading', () => paperTradingApi)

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
        result: { totalReturn: 2.5, finalCapital: 10250, totalTrades: 1, trades: [] }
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
      expect.objectContaining({ signal: 'BUY' })
    )
    expect(wrapper.text()).toContain('2.5')
  })
})
