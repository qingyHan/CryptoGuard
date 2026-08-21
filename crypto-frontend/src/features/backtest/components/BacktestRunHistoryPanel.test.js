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
})
