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
  'el-form': { ...makeComponent('ElForm'), methods: { resetFields() {} } },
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
  it.each([
    { status: 401 },
    { status: 403 },
    { response: { status: 401 } },
    { response: { status: 403 } }
  ])('clears restricted rows and editor on read denial %j', async (error) => {
    const record = {
      id: 7,
      strategyName: 'Restricted',
      parameters: { threshold: 5 },
      enabled: true
    }
    strategyApi.getStrategies.mockResolvedValue([record])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    expect(wrapper.findComponent({ name: 'ElTable' }).exists()).toBe(true)
    wrapper.vm.formRef = { resetFields: vi.fn() }
    wrapper.vm.openStrategyDialog('edit', record)
    strategyApi.getStrategies.mockRejectedValueOnce(error)
    await wrapper.vm.loadStrategies()
    expect(wrapper.vm.strategiesDataState).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false
    })
    expect(wrapper.vm.strategies).toEqual([])
    expect(wrapper.vm.dialogVisible).toBe(false)
    expect(wrapper.vm.strategyForm.strategyName).toBe('')
    expect(wrapper.findComponent({ name: 'ElTable' }).exists()).toBe(false)
    expect(elementPlus.ElMessage.warning).not.toHaveBeenCalled()
    wrapper.vm.openStrategyDialog('create')
    expect(wrapper.vm.dialogVisible).toBe(false)
    strategyApi.getStrategies.mockResolvedValueOnce([])
    await wrapper.vm.loadStrategies()
    expect(wrapper.vm.strategiesDataState.state).toBe('empty')
    wrapper.unmount()
  })

  it.each(['create', 'edit'])('does not toast a late %s success after unmount', async (mode) => {
    strategyApi.getStrategies.mockResolvedValue([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    let complete
    strategyApi[mode === 'create' ? 'createStrategy' : 'updateStrategy'].mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    wrapper.vm.dialogMode = mode
    wrapper.vm.formRef = { validate: (callback) => callback(true) }
    const pending = wrapper.vm.handleSubmit()
    wrapper.unmount()
    complete({})
    await pending
    expect(elementPlus.ElMessage.success).not.toHaveBeenCalled()
  })

  it('does not submit a pending delete confirmation after read access is denied', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    let confirm
    elementPlus.ElMessageBox.confirm.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          confirm = resolve
        })
    )
    const pending = wrapper.vm.handleDelete({ id: 7, strategyName: 'test' })
    strategyApi.getStrategies.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadStrategies()
    confirm()
    await pending
    expect(strategyApi.deleteStrategy).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('does not restore restricted data from an obsolete successful read', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    let resolveOld
    strategyApi.getStrategies.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveOld = resolve
        })
    )
    const pending = wrapper.vm.loadStrategies()
    strategyApi.getStrategies.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadStrategies()
    resolveOld([{ id: 7, strategyName: 'Restricted' }])
    await pending
    expect(wrapper.vm.strategiesDataState).toMatchObject({ state: 'permission-denied', data: null })
    expect(wrapper.vm.strategies).toEqual([])
    wrapper.unmount()
  })

  it('does not delete after confirmation outlives the page', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    let confirm
    elementPlus.ElMessageBox.confirm.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          confirm = resolve
        })
    )
    const pending = wrapper.vm.handleDelete({ id: 7, strategyName: 'test' })
    wrapper.unmount()
    confirm()
    await pending
    expect(strategyApi.deleteStrategy).not.toHaveBeenCalled()
  })

  it('does not show a late deletion failure after unmount', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
    elementPlus.ElMessageBox.confirm.mockResolvedValueOnce()
    let rejectDelete
    strategyApi.deleteStrategy.mockImplementationOnce(
      () =>
        new Promise((_, reject) => {
          rejectDelete = reject
        })
    )
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    const pending = wrapper.vm.handleDelete({ id: 7, strategyName: 'test' })
    await flushPromises()
    wrapper.unmount()
    rejectDelete(new Error('late'))
    await pending
    expect(elementPlus.ElMessage.error).not.toHaveBeenCalled()
  })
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

  it('surfaces a malformed strategy response as a retryable load error', async () => {
    strategyApi.getStrategies.mockRejectedValue(new Error('策略参数响应格式无效'))
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    expect(wrapper.vm.strategies).toEqual([])
    expect(wrapper.vm.loadError).toBe('策略参数响应格式无效')
  })

  it('renders the normalized strategy records returned by the API boundary', async () => {
    strategyApi.getStrategies.mockResolvedValue([
      {
        id: 1,
        strategyName: 'Broken Params',
        strategyType: 'PRICE_SPIKE',
        symbols: 'BTC-USDT',
        parameters: {},
        enabled: true
      }
    ])

    const wrapper = shallowMount(StrategiesWorkspace, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.vm.strategies[0].parameters).toEqual({})
    expect(wrapper.vm.strategies[0].enabled).toBe(true)
  })

  it('exposes the strategy collection state at the page boundary', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()

    const shell = wrapper.find('[data-state]')
    expect(shell.attributes('data-state')).toBe('empty')
    expect(shell.attributes('aria-busy')).toBe('false')
  })

  it('reports empty strategy lists through devLog without showing default strategies', async () => {
    strategyApi.getStrategies.mockResolvedValue([])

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

  it('does not let an obsolete strategy response overwrite the latest result', async () => {
    let resolveOld
    strategyApi.getStrategies.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveOld = resolve
        })
    )
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    const oldRequest = wrapper.vm.loadStrategies()
    const latest = [{ id: 2, strategyName: 'Latest', parameters: {}, enabled: true }]
    strategyApi.getStrategies.mockResolvedValueOnce(latest)
    await wrapper.vm.loadStrategies()
    resolveOld([{ id: 1, strategyName: 'Old', parameters: {}, enabled: true }])
    await oldRequest
    expect(wrapper.vm.strategies).toEqual(latest)
    expect(wrapper.vm.loadError).toBe('')
    wrapper.unmount()
  })

  it('keeps loading owned by the latest strategy request', async () => {
    let resolveOld
    let resolveLatest
    strategyApi.getStrategies.mockResolvedValueOnce([])
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    strategyApi.getStrategies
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
    const oldRequest = wrapper.vm.loadStrategies()
    const latestRequest = wrapper.vm.loadStrategies()
    resolveOld({ data: [] })
    await oldRequest
    expect(wrapper.vm.loading).toBe(true)
    resolveLatest({ data: [] })
    await latestRequest
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })

  it('restores the previous boolean state when toggling a strategy fails', async () => {
    strategyApi.getStrategies.mockResolvedValue([])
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

  it('does not write a late strategy response after unmount', async () => {
    let resolveRequest
    strategyApi.getStrategies.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveRequest = resolve
        })
    )
    const wrapper = shallowMount(StrategiesWorkspace, { global: { stubs } })
    await flushPromises()
    wrapper.unmount()
    resolveRequest([{ id: 8, strategyName: 'Late', parameters: {}, enabled: true }])
    await flushPromises()
    expect(wrapper.vm.strategies).toEqual([])
    expect(wrapper.vm.loading).toBe(true)
  })
})
