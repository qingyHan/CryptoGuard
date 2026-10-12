import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import BacktestRunHistoryPanel from './BacktestRunHistoryPanel.vue'

const analysisApi = vi.hoisted(() => ({
  getRecentBacktestRuns: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn()
}))

vi.mock('@/api/analysis', () => analysisApi)
vi.mock('@/utils/devLog', () => devLog)

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="header" /><slot /></section>'
})

const stubs = {
  'el-button': makeComponent('ElButton'),
  'el-card': makeComponent('ElCard'),
  'el-checkbox': makeComponent('ElCheckbox'),
  'el-empty': makeComponent('ElEmpty'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': { name: 'ElTableColumn', template: '<section />' },
  'el-tag': makeComponent('ElTag')
}

describe('BacktestRunHistoryPanel', () => {
  it.each(['old-success', 'old-denial'])(
    'does not let an older response override the latest permission decision: %s',
    async (outcome) => {
      analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([{ runId: 'a' }])
      const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
      await flushPromises()
      let resolveOld
      let rejectOld
      analysisApi.getRecentBacktestRuns.mockImplementationOnce(
        () =>
          new Promise((resolve, reject) => {
            resolveOld = resolve
            rejectOld = reject
          })
      )
      const old = wrapper.vm.fetchRuns()
      if (outcome === 'old-success')
        analysisApi.getRecentBacktestRuns.mockRejectedValueOnce({ status: 403 })
      else analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([{ runId: 'latest' }])
      await wrapper.vm.fetchRuns()
      if (outcome === 'old-success') resolveOld([{ runId: 'old' }])
      else rejectOld({ status: 403 })
      await old
      expect(wrapper.attributes('data-state')).toBe(
        outcome === 'old-success' ? 'permission-denied' : 'success'
      )
      expect(wrapper.vm.runs).toEqual(outcome === 'old-success' ? [] : [{ runId: 'latest' }])
      wrapper.unmount()
    }
  )

  it('compares known values without changing higher/lower-is-better semantics', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([])
    const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
    await flushPromises()
    const state = wrapper.vm.$.setupState
    expect(state.formatDiff({}, '3', 1)).toBe('+2.00')
    expect(state.diffClass({ higherBetter: true }, 3, 1)).toBe('diff-better')
    expect(state.diffClass({ higherBetter: false }, 3, 1)).toBe('diff-worse')
    expect(state.diffClass({ higherBetter: true }, 1, 1)).toBe('')
    expect(state.formatReturn(-1)).toBe('-1.00%')
    expect(state.formatCash(1000)).toBe('1,000.00')
    wrapper.unmount()
  })
  it.each([
    { status: 401 },
    { status: 403 },
    { response: { status: 401 } },
    { response: { status: 403 } }
  ])(
    'clears comparisons on read denial and only recovers on a successful refresh: %j',
    async (error) => {
      analysisApi.getRecentBacktestRuns.mockResolvedValue([{ runId: 'a' }, { runId: 'b' }])
      const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
      await flushPromises()
      wrapper.vm.handleRowClick({ runId: 'a' })
      wrapper.vm.handleRowClick({ runId: 'b' })
      analysisApi.getRecentBacktestRuns.mockRejectedValueOnce(error)
      await wrapper.vm.fetchRuns()
      expect(wrapper.attributes('data-state')).toBe('permission-denied')
      expect(wrapper.vm.runsDataState.data).toBeNull()
      expect(wrapper.vm.runsDataState.retryable).toBe(false)
      expect(wrapper.vm.selectedRuns).toEqual([])
      expect(wrapper.findComponent({ name: 'ElTable' }).exists()).toBe(false)
      wrapper.vm.toggleSelect('a', true)
      expect(wrapper.vm.selectedRuns).toEqual([])
      analysisApi.getRecentBacktestRuns.mockRejectedValueOnce(new Error('offline'))
      await wrapper.vm.fetchRuns()
      expect(wrapper.attributes('data-state')).toBe('permission-denied')
      analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([{ runId: 'c' }])
      await wrapper.vm.fetchRuns()
      expect(wrapper.attributes('data-state')).toBe('success')
      expect(wrapper.vm.selectedRuns).toEqual([])
      wrapper.unmount()
    }
  )

  it('reconciles selected IDs to the latest rows and clears them on failure', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([{ runId: 'a' }, { runId: 'b' }])
    const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
    await flushPromises()
    wrapper.vm.toggleSelect('a', true)
    wrapper.vm.toggleSelect('a', true)
    wrapper.vm.toggleSelect('missing', true)
    wrapper.vm.toggleSelect('b', true)
    expect(wrapper.vm.selectedRuns).toEqual(['a', 'b'])
    analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([{ runId: 'b' }, { runId: 'c' }])
    await wrapper.vm.fetchRuns()
    expect(wrapper.vm.selectedRuns).toEqual(['b'])
    analysisApi.getRecentBacktestRuns.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.fetchRuns()
    expect(wrapper.vm.selectedRuns).toEqual([])
    expect(wrapper.find('.compare-section').exists()).toBe(false)
    wrapper.unmount()
  })

  it.each([null, undefined, '', ' ', 'invalid', Infinity, false])(
    'does not present unknown metrics as zero or a favorable difference: %s',
    async (value) => {
      analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([])
      const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
      await flushPromises()
      const state = wrapper.vm.$.setupState
      for (const format of ['formatReturn', 'formatPercent', 'formatNumber', 'formatCash'])
        expect(state[format](value)).toBe('--')
      expect(state.formatDiff({ higherBetter: true }, value, 2)).toBe('--')
      expect(state.diffClass({ higherBetter: true }, value, 2)).toBe('')
      expect(state.returnClass(value)).toBe('')
      expect(state.formatReturn(0)).toBe('+0.00%')
      expect(state.formatNumber('1.25')).toBe('1.25')
      wrapper.unmount()
    }
  )
  it.each(['resolve', 'reject'])(
    'ignores history completion after unmount: %s',
    async (outcome) => {
      let settle
      analysisApi.getRecentBacktestRuns.mockImplementationOnce(
        () =>
          new Promise((resolve, reject) => {
            settle = outcome === 'resolve' ? resolve : reject
          })
      )
      const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
      const state = wrapper.vm.$.setupState
      wrapper.unmount()
      settle(outcome === 'resolve' ? [{ runId: 'late' }] : new Error('late'))
      await flushPromises()
      expect(state.runs).toEqual([])
      expect(state.loadError).toBe(false)
      expect(state.loading).toBe(true)
      expect(devLog.devError).not.toHaveBeenCalled()
    }
  )
  beforeEach(() => {
    analysisApi.getRecentBacktestRuns.mockReset()
    devLog.devError.mockReset()
  })

  it('loads recent backtest runs for comparison', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValue([
      {
        runId: 'run-1',
        strategyType: 'MACD',
        symbol: 'BTC-USDT',
        totalReturn: 3.2,
        maxDrawdown: 1.1,
        sharpeRatio: 1.4,
        status: 'COMPLETED',
        createdAt: '2026-06-19T00:00:00Z'
      }
    ])

    const wrapper = shallowMount(BacktestRunHistoryPanel, {
      global: { stubs }
    })

    await flushPromises()

    expect(analysisApi.getRecentBacktestRuns).toHaveBeenCalledWith(20)
    expect(wrapper.vm.runs).toHaveLength(1)
    expect(wrapper.vm.loading).toBe(false)
    expect(wrapper.attributes('data-state')).toBe('success')
  })

  it('clears stale history and routes diagnostics through devError when loading fails', async () => {
    const error = new Error('history service unavailable')
    analysisApi.getRecentBacktestRuns.mockRejectedValue(error)

    const wrapper = shallowMount(BacktestRunHistoryPanel, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.vm.runs).toEqual([])
    expect(wrapper.vm.loading).toBe(false)
    expect(wrapper.attributes('data-state')).toBe('error')
    expect(devLog.devError).toHaveBeenCalledWith('获取回测历史失败:', error)
  })

  it('toggles a selected run off when its row is clicked again', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValue([{ runId: 'run-1' }])
    const wrapper = shallowMount(BacktestRunHistoryPanel, {
      global: { stubs }
    })
    await flushPromises()

    wrapper.vm.handleRowClick({ runId: 'run-1' })
    expect(wrapper.vm.selectedRuns).toEqual(['run-1'])

    wrapper.vm.handleRowClick({ runId: 'run-1' })
    expect(wrapper.vm.selectedRuns).toEqual([])
  })

  it('keeps the latest refresh result and loading state during concurrent requests', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValueOnce([])
    const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
    await flushPromises()

    let resolveOld
    let resolveLatest
    analysisApi.getRecentBacktestRuns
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

    const oldRequest = wrapper.vm.fetchRuns()
    const latestRequest = wrapper.vm.fetchRuns()
    resolveLatest([{ runId: 'latest' }])
    await latestRequest
    resolveOld([{ runId: 'old' }])
    await oldRequest

    expect(wrapper.vm.runs).toEqual([{ runId: 'latest' }])
    expect(wrapper.vm.loading).toBe(false)
  })

  it('marks malformed history responses as retryable errors instead of empty success', async () => {
    analysisApi.getRecentBacktestRuns.mockResolvedValue({ data: { records: [] } })
    const wrapper = shallowMount(BacktestRunHistoryPanel, { global: { stubs } })
    await flushPromises()

    expect(wrapper.vm.runs).toEqual([])
    expect(wrapper.vm.loadError).toBe(true)
    expect(wrapper.attributes('data-state')).toBe('error')
    expect(devLog.devError).toHaveBeenCalledWith(
      '获取回测历史失败:',
      expect.objectContaining({ message: '回测历史响应格式无效' })
    )
  })
})
