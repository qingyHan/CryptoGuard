import { describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import { shallowMount } from '@vue/test-utils'
import BacktestConfigPanel from './BacktestConfigPanel.vue'
import BacktestResultPanel from './BacktestResultPanel.vue'
import BacktestAttributionPanel from '../../analysis/components/BacktestAttributionPanel.vue'

const chart = vi.hoisted(() => ({ setOption: vi.fn() }))
vi.mock('@/composables/useECharts', () => ({
  useECharts: () => ({ chartRef: ref(null), setOption: chart.setOption })
}))

const Passthrough = {
  template: '<div><slot name="header" /><slot name="image" /><slot /></div>'
}

const ButtonStub = {
  emits: ['click'],
  template: '<button type="button" @click="$emit(\'click\')"><slot /></button>'
}

const stubs = {
  'el-button': ButtonStub,
  'el-card': Passthrough,
  'el-col': Passthrough,
  'el-date-picker': Passthrough,
  'el-divider': Passthrough,
  'el-empty': {
    props: ['description'],
    template: '<div>{{ description }}<slot name="image" /><slot /></div>'
  },
  'el-form': Passthrough,
  'el-form-item': Passthrough,
  'el-icon': Passthrough,
  'el-input-number': Passthrough,
  'el-option': { template: '<option />' },
  'el-row': Passthrough,
  'el-select': Passthrough,
  'el-table': Passthrough,
  'el-table-column': Passthrough,
  'el-tag': Passthrough,
  SymbolSelector: { template: '<div />' },
  TrendCharts: { template: '<span />' },
  VideoPlay: { template: '<span />' }
}

const form = {
  strategy: 'MACD',
  symbol: 'BTC-USDT',
  startTime: new Date('2026-05-01T00:00:00Z'),
  endTime: new Date('2026-05-02T00:00:00Z'),
  dataSource: 'KLINE',
  engineMode: 'BAR',
  interval: '1m',
  initialCapital: 10000,
  feeRate: 0.001,
  slippageBps: 5,
  positionSize: 0.95,
  fastPeriod: 12,
  slowPeriod: 26,
  signalPeriod: 9
}

describe('Backtest section components', () => {
  it.each([
    [0, '不可计算'],
    [10000, '10.00%']
  ])('renders equity return with capital %s', (initialCapital, expected) => {
    chart.setOption.mockClear()
    const wrapper = shallowMount(BacktestResultPanel, {
      props: { initialCapital, result: { equityCurve: [11000], trades: [] } },
      global: { stubs }
    })
    wrapper.vm.renderEquityChart()
    expect(chart.setOption).toHaveBeenCalled()
    const option = chart.setOption.mock.lastCall[0]
    const html = option.tooltip.formatter([{ value: 11000, axisValue: 'T+0' }])
    expect(html).toContain(expected)
    expect(html).not.toMatch(/Infinity|NaN/)
    wrapper.unmount()
  })

  it.each([null, {}, 'invalid', [{ signal: 'MACD', profit: 1 }]])(
    'passes only arrays to the attribution table: %j',
    (profitBySignal) => {
      const table = { name: 'AttributionTable', props: ['data'], template: '<div />' }
      const wrapper = shallowMount(BacktestAttributionPanel, {
        props: { data: { profitBySignal } },
        global: { stubs: { ...stubs, 'el-table': table } }
      })
      expect(wrapper.findComponent(table).props('data')).toEqual(
        Array.isArray(profitBySignal) ? profitBySignal : []
      )
      wrapper.unmount()
    }
  )
  it('renders the backtest config panel and emits run', async () => {
    const wrapper = shallowMount(BacktestConfigPanel, {
      props: {
        form,
        rules: {},
        strategies: [{ label: 'MACD 策略', value: 'MACD', disabled: false }],
        loading: false
      },
      global: { stubs }
    })

    expect(wrapper.text()).toContain('回测参数配置')
    expect(wrapper.text()).toContain('MACD 参数')

    await wrapper.find('button').trigger('click')
    expect(wrapper.emitted('run')).toHaveLength(1)
  })

  it('renders result metrics and empty state branches', () => {
    const resultWrapper = shallowMount(BacktestResultPanel, {
      props: {
        currentRunId: 'run-123456789',
        initialCapital: 10000,
        result: {
          totalReturn: 12.34,
          finalCapital: 11234,
          totalTrades: 3,
          winRate: 66.67,
          maxDrawdown: 4.56,
          sharpeRatio: 1.23,
          winningTrades: 2,
          losingTrades: 1,
          sortinoRatio: 1.5,
          calmarRatio: 2.2,
          profitFactor: 1.8,
          totalFees: 12,
          totalSlippage: 3,
          trades: []
        }
      },
      global: { stubs }
    })

    expect(resultWrapper.text()).toContain('回测结果统计')
    expect(resultWrapper.text()).toContain('12.34%')
    expect(resultWrapper.text()).toContain('Run run-1234')

    const emptyWrapper = shallowMount(BacktestResultPanel, {
      props: { result: null },
      global: { stubs }
    })
    expect(emptyWrapper.text()).toContain('配置参数后点击开始回测')
  })
})
