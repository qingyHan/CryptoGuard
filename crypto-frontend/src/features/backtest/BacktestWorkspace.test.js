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
  it('keeps result capital tied to the submitted run when the form changes', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    backtestApi.createBacktestRun.mockResolvedValue({ runId: 'a'.repeat(32) })
    let finish
    backtestApi.getBacktestRun.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    const pending = wrapper.vm.runBacktest()
    await flushPromises()
    wrapper.vm.backtestForm.initialCapital = 25000
    finish({ totalReturn: 3, equityCurve: [{ timestamp: 1, equity: 10300 }] })
    await pending
    await flushPromises()
    expect(backtestApi.createBacktestRun).toHaveBeenCalledWith(
      expect.objectContaining({ initialCash: 10000 })
    )
    expect(
      wrapper.findComponent({ name: 'BacktestResultPanel' }).attributes('initial-capital')
    ).toBe('10000')
    wrapper.vm.backtestForm.initialCapital = 50000
    await flushPromises()
    expect(
      wrapper.findComponent({ name: 'BacktestResultPanel' }).attributes('initial-capital')
    ).toBe('10000')
    wrapper.unmount()
  })
  it('does not submit when validation finishes after unmount', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    let finish
    wrapper.vm.$.setupState.configPanelRef.validate.mockReturnValue(
      new Promise((resolve) => {
        finish = resolve
      })
    )
    const pending = wrapper.vm.runBacktest()
    wrapper.unmount()
    finish(true)
    await pending
    expect(backtestApi.createBacktestRun).not.toHaveBeenCalled()
  })

  it.each(['resolve', 'reject'])('ignores source-account %s after unmount', async (outcome) => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    let finish
    backtestApi.createPaperTradingAccountFromBacktest.mockImplementationOnce(
      () =>
        new Promise((resolve, reject) => {
          finish = outcome === 'resolve' ? resolve : reject
        })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    const pending = wrapper.vm.continueInPaperTrading('a'.repeat(32))
    wrapper.unmount()
    finish(outcome === 'resolve' ? { data: { accountId: 'late' } } : new Error('late'))
    await pending
    expect(useRouter().push).not.toHaveBeenCalled()
    expect(elementPlus.ElMessage.error).not.toHaveBeenCalled()
    expect(devLog.devError).not.toHaveBeenCalled()
  })

  it('prevents duplicate source-account requests while the first is pending', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    let finish
    backtestApi.createPaperTradingAccountFromBacktest.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    const first = wrapper.vm.continueInPaperTrading('a'.repeat(32))
    await wrapper.vm.continueInPaperTrading('a'.repeat(32))
    expect(backtestApi.createPaperTradingAccountFromBacktest).toHaveBeenCalledOnce()
    finish({ data: { accountId: 'one' } })
    await first
    expect(useRouter().push).toHaveBeenCalledOnce()
    wrapper.unmount()
  })

  it.each(['resolve', 'reject'])('ignores strategy catalog %s after unmount', async (outcome) => {
    let finish
    backtestApi.getAvailableStrategies.mockImplementationOnce(
      () =>
        new Promise((resolve, reject) => {
          finish = outcome === 'resolve' ? resolve : reject
        })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    const state = wrapper.vm.$.setupState
    const original = state.strategies
    wrapper.unmount()
    finish(outcome === 'resolve' ? ['NEW'] : new Error('late'))
    await flushPromises()
    expect(state.strategies).toEqual(original)
    expect(state.strategyLoadWarning).toBe('')
    expect(devLog.devWarn).not.toHaveBeenCalled()
  })

  it('preserves the latest strategy catalog when an old request finishes last', async () => {
    let finish
    backtestApi.getAvailableStrategies.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    backtestApi.getAvailableStrategies.mockResolvedValueOnce(['RSI'])
    await wrapper.vm.loadStrategies()
    finish(['MACD'])
    await flushPromises()
    expect(wrapper.vm.strategies.map((item) => item.value)).toEqual(['RSI'])
    wrapper.unmount()
  })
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

  it('does not silently treat a malformed strategy catalog as an empty catalog', async () => {
    backtestApi.getAvailableStrategies.mockRejectedValue(new Error('strategy payload invalid'))
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    expect(wrapper.vm.strategies.length).toBeGreaterThan(0)
    expect(wrapper.vm.strategyLoadWarning).toContain('策略目录暂不可用')
    expect(wrapper.find('[role="status"]').exists()).toBe(true)
  })

  it('exposes the unified data state on the page shell', async () => {
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()

    const shell = wrapper.find('[data-state]')
    expect(shell.attributes('data-state')).toBe('empty')
    expect(shell.attributes('aria-busy')).toBe('false')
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

  it('keeps the latest concurrent backtest result and loading state', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    let resolveOld
    let resolveLatest
    backtestApi.createBacktestRun
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveOld = resolve
          })
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveLatest = resolve
          })
      )
    const oldRun = wrapper.vm.runBacktest()
    const latestRun = wrapper.vm.runBacktest()
    await flushPromises()
    resolveLatest({ runId: 'latest' })
    backtestApi.getBacktestRun.mockResolvedValueOnce({ totalReturn: 9, trades: [] })
    await latestRun
    resolveOld({ runId: 'old' })
    await oldRun
    expect(wrapper.vm.currentRunId).toBe('latest')
    expect(wrapper.vm.backtestResult).toMatchObject({ totalReturn: 9 })
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })

  it('marks malformed run responses as a retryable page error', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    backtestApi.createBacktestRun.mockResolvedValue({ data: {} })
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    await wrapper.vm.runBacktest()
    expect(wrapper.vm.backtestError).toBe(true)
    expect(wrapper.vm.backtestDataState.state).toBe('error')
    expect(wrapper.vm.backtestDataState.retryable).toBe(true)
    wrapper.unmount()
  })

  it('does not request details after the workspace is unmounted', async () => {
    backtestApi.getAvailableStrategies.mockResolvedValue([])
    let resolveRun
    backtestApi.createBacktestRun.mockReturnValue(
      new Promise((resolve) => {
        resolveRun = resolve
      })
    )
    const wrapper = shallowMount(BacktestWorkspace, { global: { stubs } })
    await flushPromises()
    const runPromise = wrapper.vm.runBacktest()
    await flushPromises()
    wrapper.unmount()
    resolveRun({ runId: 'a'.repeat(32) })
    await runPromise
    expect(backtestApi.getBacktestRun).not.toHaveBeenCalled()
  })
})
