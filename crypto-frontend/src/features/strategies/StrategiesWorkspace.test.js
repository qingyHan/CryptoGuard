import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import StrategiesWorkspace from './StrategiesWorkspace.vue'

const strategyApi = vi.hoisted(() => ({
  createStrategy: vi.fn(),
  deleteStrategy: vi.fn(),
  getStrategies: vi.fn(),
  toggleStrategy: vi.fn(),
  updateStrategy: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn(),
  devLog: vi.fn(),
  devWarn: vi.fn()
}))

const elementPlus = vi.hoisted(() => {
  const makeElement = (name) => ({
    name,
    template: '<section><slot name="footer" /><slot /></section>'
  })
  return {
    ElAlert: makeElement('ElAlert'),
    ElButton: makeElement('ElButton'),
    ElCard: makeElement('ElCard'),
    ElDialog: makeElement('ElDialog'),
    ElForm: makeElement('ElForm'),
    ElFormItem: makeElement('ElFormItem'),
    ElIcon: makeElement('ElIcon'),
    ElInput: makeElement('ElInput'),
    ElInputNumber: makeElement('ElInputNumber'),
    ElLoadingDirective: {},
    ElMessage: {
      error: vi.fn(),
      success: vi.fn(),
      warning: vi.fn()
    },
    ElMessageBox: {
      confirm: vi.fn()
    },
    ElOption: makeElement('ElOption'),
    ElSelect: makeElement('ElSelect'),
    ElSwitch: makeElement('ElSwitch'),
    ElTable: makeElement('ElTable'),
    ElTableColumn: { name: 'ElTableColumn', template: '<section />' },
    ElTag: makeElement('ElTag')
  }
})

vi.mock('@/api/strategy', () => strategyApi)
vi.mock('@/utils/devLog', () => devLog)
vi.mock('element-plus', () => elementPlus)

const makeComponent = (name) => ({
  name,
  template: '<section><slot name="footer" /><slot /></section>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  SymbolSelector: makeComponent('SymbolSelector'),
  'el-alert': makeComponent('ElAlert'),
  'el-button': makeComponent('ElButton'),
  'el-card': makeComponent('ElCard'),
  'el-dialog': makeComponent('ElDialog'),
  'el-form': makeComponent('ElForm'),
  'el-form-item': makeComponent('ElFormItem'),
  'el-input': makeComponent('ElInput'),
  'el-input-number': makeComponent('ElInputNumber'),
  'el-option': makeComponent('ElOption'),
  'el-select': makeComponent('ElSelect'),
  'el-switch': makeComponent('ElSwitch'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': { name: 'ElTableColumn', template: '<section />' },
  'el-tag': makeComponent('ElTag')
}

describe('StrategiesWorkspace', () => {
  beforeEach(() => {
    strategyApi.createStrategy.mockReset()
    strategyApi.deleteStrategy.mockReset()
    strategyApi.getStrategies.mockReset()
    strategyApi.toggleStrategy.mockReset()
    strategyApi.updateStrategy.mockReset()
    devLog.devError.mockReset()
    devLog.devLog.mockReset()
    devLog.devWarn.mockReset()
    elementPlus.ElMessage.error.mockReset()
    elementPlus.ElMessage.success.mockReset()
    elementPlus.ElMessage.warning.mockReset()
  })

  it('falls back invalid strategy parameters and routes parse diagnostics through devWarn', async () => {
    strategyApi.getStrategies.mockResolvedValue({
      data: [
        {
          id: 1,
          strategyName: 'Broken Params',
          strategyType: 'PRICE_SPIKE',
          symbols: 'BTC-USDT',
          parameters: '{bad json',
          enabled: '1'
        }
      ]
    })

    const wrapper = shallowMount(StrategiesWorkspace, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.vm.strategies[0].parameters).toEqual({})
    expect(wrapper.vm.strategies[0].enabled).toBe(true)
    expect(devLog.devWarn).toHaveBeenCalledWith(
      'Failed to parse parameters:',
      expect.any(SyntaxError)
    )
  })

  it('reports empty strategy lists through devLog without showing default strategies', async () => {
    strategyApi.getStrategies.mockResolvedValue({ data: [] })

    const wrapper = shallowMount(StrategiesWorkspace, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.vm.strategies).toEqual([])
    expect(devLog.devLog).toHaveBeenCalledWith('暂无策略配置，请创建新策略')
  })

  it('clears strategies and routes load failures through devError while preserving user warning', async () => {
    const error = new Error('strategy service unavailable')
    strategyApi.getStrategies.mockRejectedValue(error)

    const wrapper = shallowMount(StrategiesWorkspace, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.vm.strategies).toEqual([])
    expect(wrapper.vm.loadError).toBe('strategy service unavailable')
    expect(devLog.devError).toHaveBeenCalledWith('加载策略列表失败:', error)
    expect(elementPlus.ElMessage.warning).toHaveBeenCalledWith('加载策略列表失败，请检查网络连接')
  })

  it('restores the previous boolean state when toggling a strategy fails', async () => {
    strategyApi.getStrategies.mockResolvedValue({ data: [] })
    strategyApi.toggleStrategy.mockRejectedValue(new Error('toggle unavailable'))

    const wrapper = shallowMount(StrategiesWorkspace, {
      global: { stubs }
    })
    await flushPromises()

    const strategy = { id: 7, enabled: false }
    await wrapper.vm.toggleStrategy(strategy, false)

    expect(strategyApi.toggleStrategy).toHaveBeenCalledWith(7, false)
    expect(strategy.enabled).toBe(true)
    expect(elementPlus.ElMessage.error).toHaveBeenCalledWith('toggle unavailable')
  })
})
