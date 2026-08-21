import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { useRouter } from 'vue-router'
import BacktestWorkspace from './BacktestWorkspace.vue'

const backtestApi = vi.hoisted(() => ({
  createBacktestRun: vi.fn(),
  createPaperTradingAccountFromBacktest: vi.fn(),
  getBacktestRun: vi.fn(),
  getAvailableStrategies: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn(),
  devWarn: vi.fn()
}))

const elementPlus = vi.hoisted(() => ({
  ElAlert: { name: 'ElAlert', template: '<section />' },
  ElButton: { name: 'ElButton', template: '<button><slot /></button>' },
  ElMessage: {
    error: vi.fn(),
    success: vi.fn(),
    warning: vi.fn()
  },
  ElRow: { name: 'ElRow', template: '<section><slot /></section>' },
  ElCol: { name: 'ElCol', template: '<section><slot /></section>' }
}))

vi.mock('@/api/backtest', () => backtestApi)
vi.mock('vue-router', () => ({
  useRouter: vi.fn()
}))
vi.mock('@/utils/devLog', () => devLog)
vi.mock('element-plus', () => elementPlus)

const makeComponent = (name) => ({
  name,
  template: '<section><slot /></section>'
})

const BacktestConfigPanelStub = defineComponent({
  name: 'BacktestConfigPanel',
  props: {
    strategies: {
      type: Array,
      default: () => []
    }
  },
  emits: ['run'],
  setup(props, { emit, expose }) {
    expose({
      validate: vi.fn().mockResolvedValue(true)
    })
    return () =>
      h('button', { type: 'button', onClick: () => emit('run') }, [
        'run ',
        props.strategies?.map((strategy) => strategy.label).join(',')
      ])
  }
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  'el-alert': makeComponent('ElAlert'),
  'el-button': makeComponent('ElButton'),
  'el-row': makeComponent('ElRow'),
  'el-col': makeComponent('ElCol'),
  BacktestConfigPanel: BacktestConfigPanelStub,
  BacktestResultPanel: makeComponent('BacktestResultPanel'),
  BacktestRunHistoryPanel: makeComponent('BacktestRunHistoryPanel')
}

describe('BacktestWorkspace', () => {
  beforeEach(() => {
    useRouter.mockReturnValue({ push: vi.fn().mockResolvedValue(undefined) })
    backtestApi.createBacktestRun.mockReset()
    backtestApi.createPaperTradingAccountFromBacktest.mockReset()
    backtestApi.getBacktestRun.mockReset()
    backtestApi.getAvailableStrategies.mockReset()
    devLog.devError.mockReset()
    devLog.devWarn.mockReset()
    elementPlus.ElMessage.error.mockReset()
    elementPlus.ElMessage.success.mockReset()
    elementPlus.ElMessage.warning.mockReset()
  })

  it('keeps default strategy options and reports a dev warning when strategy loading fails', async () => {
    const error = new Error('strategy service unavailable')
    backtestApi.getAvailableStrategies.mockRejectedValue(error)

    const wrapper = shallowMount(BacktestWorkspace, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('MACD 策略')
    expect(wrapper.vm.strategyLoadWarning).toContain('当前使用内置策略清单')
    expect(devLog.devWarn).toHaveBeenCalledWith('加载策略列表失败，使用默认列表:', error)
  })

  it('creates a paper account from only a valid persisted run ID and navigates with account ID only', async () => {
    const push = vi.fn().mockResolvedValue(undefined)
    useRouter.mockReturnValue({ push })
    backtestApi.createPaperTradingAccountFromBacktest.mockResolvedValue({
      data: { accountId: 'paper-source-123' }
    })

    const wrapper = shallowMount(BacktestWorkspace, {
      global: { stubs }
    })
    await flushPromises()

    await wrapper.vm.continueInPaperTrading('a'.repeat(32))

    expect(backtestApi.createPaperTradingAccountFromBacktest).toHaveBeenCalledWith('a'.repeat(32))
    expect(push).toHaveBeenCalledWith({
      name: 'PaperTrading',
      query: { accountId: 'paper-source-123' }
    })
  })

  it('does not call the source-account endpoint for an invalid run ID', async () => {
    const wrapper = shallowMount(BacktestWorkspace, {
      global: { stubs }
    })
    await flushPromises()

    await wrapper.vm.continueInPaperTrading('invalid')

    expect(backtestApi.createPaperTradingAccountFromBacktest).not.toHaveBeenCalled()
    expect(elementPlus.ElMessage.warning).toHaveBeenCalledWith('当前回测运行不可用于创建模拟盘')
  })

  it('reports run failures through devError while keeping the user-facing error message', async () => {
    const error = new Error('run service unavailable')
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    backtestApi.createBacktestRun.mockRejectedValue(error)

    const wrapper = shallowMount(BacktestWorkspace, {
      global: { stubs }
    })

    await flushPromises()
    await wrapper.find('button').trigger('click')
    await flushPromises()

    expect(backtestApi.createBacktestRun).toHaveBeenCalledTimes(1)
    expect(devLog.devError).toHaveBeenCalledWith('回测错误:', error)
    expect(elementPlus.ElMessage.error).toHaveBeenCalledWith(
      '回测请求失败: run service unavailable'
    )
  })
})
