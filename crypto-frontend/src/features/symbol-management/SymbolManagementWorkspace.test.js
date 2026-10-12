import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import SymbolManagementWorkspace from './SymbolManagementWorkspace.vue'

const symbolApi = vi.hoisted(() => ({
  addSymbolConfig: vi.fn(),
  batchDeleteSymbols: vi.fn(),
  batchImportSymbolCandidates: vi.fn(),
  deleteSymbolConfig: vi.fn(),
  getSupportedQuoteCurrencies: vi.fn(),
  getSymbolCandidates: vi.fn(),
  querySymbolConfigs: vi.fn(),
  syncAdminSymbols: vi.fn(),
  toggleSymbolStatus: vi.fn(),
  updateCandidateSymbolStatus: vi.fn(),
  updateSymbolConfig: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn(),
  devWarn: vi.fn()
}))

const elementPlus = vi.hoisted(() => {
  const makeElement = (name) => ({
    name,
    template:
      '<section><slot name="header" /><slot name="footer" /><slot name="prefix" /><slot /></section>'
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
    ElPagination: makeElement('ElPagination'),
    ElSelect: makeElement('ElSelect'),
    ElSwitch: makeElement('ElSwitch'),
    ElTable: makeElement('ElTable'),
    ElTableColumn: { name: 'ElTableColumn', template: '<section />' },
    ElTag: makeElement('ElTag')
  }
})

vi.mock('@/api/symbolConfig', () => symbolApi)
vi.mock('@/utils/devLog', () => devLog)
vi.mock('element-plus', () => elementPlus)

const makeComponent = (name) => ({
  name,
  template:
    '<section><slot name="header" /><slot name="footer" /><slot name="prefix" /><slot /></section>'
})

const stubs = {
  PageShell: makeComponent('PageShell'),
  'el-alert': makeComponent('ElAlert'),
  'el-button': makeComponent('ElButton'),
  'el-card': makeComponent('ElCard'),
  'el-dialog': makeComponent('ElDialog'),
  'el-form': makeComponent('ElForm'),
  'el-form-item': makeComponent('ElFormItem'),
  'el-icon': makeComponent('ElIcon'),
  'el-input': makeComponent('ElInput'),
  'el-input-number': makeComponent('ElInputNumber'),
  'el-option': makeComponent('ElOption'),
  'el-pagination': makeComponent('ElPagination'),
  'el-select': makeComponent('ElSelect'),
  'el-switch': makeComponent('ElSwitch'),
  'el-table': makeComponent('ElTable'),
  'el-table-column': { name: 'ElTableColumn', template: '<section />' },
  'el-tag': makeComponent('ElTag')
}

const mountWorkspace = async () => {
  const wrapper = shallowMount(SymbolManagementWorkspace, {
    global: { stubs }
  })
  await flushPromises()
  return wrapper
}

describe('SymbolManagementWorkspace', () => {
  it('serializes candidate status changes per symbol and preserves state on failure', async () => {
    const wrapper = await mountWorkspace()
    const row = { symbol: 'BTC-USDT', enabled: true }
    let reject
    symbolApi.updateCandidateSymbolStatus.mockImplementationOnce(
      () =>
        new Promise((_, no) => {
          reject = no
        })
    )
    const pending = wrapper.vm.handleCandidateStatusChange(row, true)
    await wrapper.vm.handleCandidateStatusChange(row, false)
    expect(symbolApi.updateCandidateSymbolStatus).toHaveBeenCalledTimes(1)
    reject(new Error('offline'))
    await pending
    expect(row.enabled).toBe(true)
    symbolApi.updateCandidateSymbolStatus.mockResolvedValueOnce({})
    await wrapper.vm.handleCandidateStatusChange(row, false)
    expect(row.enabled).toBe(false)
    wrapper.unmount()
  })
  it('does not start a second catalog synchronization while the first is pending', async () => {
    const wrapper = await mountWorkspace()
    let resolve
    symbolApi.syncAdminSymbols.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const pending = wrapper.vm.handleSyncCatalog()
    await wrapper.vm.handleSyncCatalog()
    expect(symbolApi.syncAdminSymbols).toHaveBeenCalledTimes(1)
    resolve({ inserted: 0 })
    await pending
    expect(wrapper.vm.syncLoading).toBe(false)
    wrapper.unmount()
  })
  it('keeps a visible candidate failure until a successful retry', async () => {
    const wrapper = await mountWorkspace()
    symbolApi.getSymbolCandidates.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.loadCandidatePoolForBatch()
    expect(wrapper.vm.candidatePoolDataState.state).toBe('error')
    expect(wrapper.find('[title="候选池加载失败，请刷新重试"]').exists()).toBe(true)
    await wrapper.vm.loadCandidatePoolForBatch()
    expect(wrapper.find('[title="候选池加载失败，请刷新重试"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('clears candidate rows and selection while refreshing and refuses stale imports', async () => {
    const wrapper = await mountWorkspace()
    const state = wrapper.vm.$.setupState
    state.candidatePoolRows = [{ symbol: 'BTC-USDT' }]
    state.candidateSelectedSymbols = ['BTC-USDT']
    let resolve
    symbolApi.getSymbolCandidates.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const pending = state.loadCandidatePoolForBatch()
    expect(state.candidatePoolRows).toEqual([])
    expect(state.candidateSelectedSymbols).toEqual([])
    state.handleCandidateSelectionChange([{ symbol: 'BTC-USDT' }])
    await state.handleBatchImportCandidates()
    expect(symbolApi.batchImportSymbolCandidates).not.toHaveBeenCalled()
    resolve([{ symbol: 'ETH-USDT' }])
    await pending
    state.handleCandidateSelectionChange([{ symbol: 'BTC-USDT' }, { symbol: 'ETH-USDT' }])
    expect(state.candidateSelectedSymbols).toEqual(['ETH-USDT'])
    wrapper.unmount()
  })
  it('submits a snapshot of candidate selection only once while import is pending', async () => {
    const wrapper = await mountWorkspace()
    const state = wrapper.vm.$.setupState
    state.candidatePoolRows = [{ symbol: 'BTC-USDT' }]
    state.candidateSelectedSymbols = ['BTC-USDT']
    let resolve
    symbolApi.batchImportSymbolCandidates.mockImplementationOnce(
      () =>
        new Promise((yes) => {
          resolve = yes
        })
    )
    const pending = state.handleBatchImportCandidates()
    await state.handleBatchImportCandidates()
    state.candidateSelectedSymbols.push('ETH-USDT')
    expect(symbolApi.batchImportSymbolCandidates).toHaveBeenCalledTimes(1)
    expect(symbolApi.batchImportSymbolCandidates.mock.calls[0][0]).toEqual(['BTC-USDT'])
    resolve({ importedCount: 1 })
    await pending
    wrapper.unmount()
  })
  it('does not submit a delete confirmation after read access is revoked', async () => {
    const wrapper = await mountWorkspace()
    let confirm
    elementPlus.ElMessageBox.confirm.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          confirm = resolve
        })
    )
    const pending = wrapper.vm.handleDelete(3)
    symbolApi.querySymbolConfigs.mockRejectedValueOnce({ status: 401 })
    await wrapper.vm.loadSymbolConfigs()
    confirm()
    await pending
    expect(symbolApi.deleteSymbolConfig).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('does not repopulate candidates from a request started before access was revoked', async () => {
    const wrapper = await mountWorkspace()
    let complete
    symbolApi.getSymbolCandidates.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          complete = resolve
        })
    )
    const pending = wrapper.vm.loadSymbolCandidates()
    symbolApi.querySymbolConfigs.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadSymbolConfigs()
    complete([{ symbol: 'private' }])
    await pending
    expect(wrapper.vm.candidateSymbols).toEqual([])
    expect(wrapper.vm.candidateLoadingForForm).toBe(false)
    expect(wrapper.vm.symbolConfigDataState.state).toBe('permission-denied')
    wrapper.unmount()
  })

  it('does not restore access when a permission recheck has a network failure', async () => {
    const wrapper = await mountWorkspace()
    symbolApi.querySymbolConfigs.mockRejectedValueOnce({ status: 403 })
    await wrapper.vm.loadSymbolConfigs()
    symbolApi.querySymbolConfigs.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.loadSymbolConfigs()
    expect(wrapper.vm.symbolConfigDataState).toMatchObject({
      state: 'permission-denied',
      data: null
    })
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })
  it.each([
    'loadSymbolConfigs',
    'loadSymbolCandidates',
    'loadQuoteCurrencies',
    'loadCandidatePoolForBatch'
  ])('clears restricted data when %s denies access', async (method) => {
    const wrapper = await mountWorkspace()
    wrapper.vm.symbolList = [{ id: 3, symbol: 'private' }]
    wrapper.vm.selectedIds = [3]
    wrapper.vm.openEditDialog({ id: 3, symbol: 'private' })
    const apiMethod =
      method === 'loadSymbolConfigs'
        ? 'querySymbolConfigs'
        : method === 'loadQuoteCurrencies'
          ? 'getSupportedQuoteCurrencies'
          : 'getSymbolCandidates'
    symbolApi[apiMethod].mockRejectedValueOnce({ status: 403 })
    await wrapper.vm[method]()
    expect(wrapper.vm.symbolConfigDataState).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false
    })
    expect(wrapper.vm.symbolList).toEqual([])
    expect(wrapper.vm.selectedIds).toEqual([])
    expect(wrapper.vm.formData.id).toBe(null)
    expect(wrapper.vm.dialogVisible).toBe(false)
    await wrapper.vm.handleSyncCatalog()
    expect(symbolApi.syncAdminSymbols).not.toHaveBeenCalled()
    await wrapper.vm.loadSymbolConfigs()
    expect(wrapper.vm.symbolConfigDataState.state).toBe('empty')
    wrapper.unmount()
  })
  beforeEach(() => {
    for (const mock of Object.values(symbolApi)) {
      mock.mockReset()
    }
    devLog.devError.mockReset()
    devLog.devWarn.mockReset()
    elementPlus.ElMessage.error.mockReset()
    elementPlus.ElMessage.success.mockReset()
    elementPlus.ElMessage.warning.mockReset()

    symbolApi.querySymbolConfigs.mockResolvedValue({ records: [], total: 0 })
    symbolApi.getSymbolCandidates.mockResolvedValue([])
    symbolApi.getSupportedQuoteCurrencies.mockResolvedValue([])
    symbolApi.syncAdminSymbols.mockResolvedValue({ inserted: 0, updated: 0, skipped: 0 })
  })

  it('exposes the primary symbol configuration state at the page boundary', async () => {
    const wrapper = await mountWorkspace()
    const shell = wrapper.find('[data-state]')
    expect(shell.attributes('data-state')).toBe('empty')
    expect(shell.attributes('aria-busy')).toBe('false')
  })

  it.each([
    null,
    { records: {}, total: 0 },
    { records: [null], total: 1 },
    { records: [[]], total: 1 },
    { records: ['invalid'], total: 1 },
    { records: [], total: -1 },
    { records: [], total: 1.5 },
    { records: [], total: null },
    { records: [], total: '' },
    { records: [], total: 'invalid' }
  ])('reports malformed pagination as a retryable error: %j', async (response) => {
    symbolApi.querySymbolConfigs.mockResolvedValue(response)
    const wrapper = await mountWorkspace()
    expect(wrapper.find('[data-state]').attributes('data-state')).toBe('error')
    expect(wrapper.vm.symbolConfigDataState.retryable).toBe(true)
    expect(wrapper.vm.loadError).toContain('分页响应格式无效')
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })

  it('keeps legitimate rows and numeric string totals', async () => {
    const records = [{ id: 1, symbol: 'BTC-USDT' }]
    symbolApi.querySymbolConfigs.mockResolvedValue({ records, total: '1' })
    const wrapper = await mountWorkspace()
    expect(wrapper.vm.symbolList).toEqual(records)
    expect(wrapper.vm.pagination.total).toBe(1)
    expect(wrapper.find('[data-state]').attributes('data-state')).toBe('success')
    wrapper.unmount()
  })

  it.each(['resolve', 'reject'])(
    'ignores obsolete query %s after the latest query succeeds',
    async (outcome) => {
      const wrapper = await mountWorkspace()
      let finishOld
      symbolApi.querySymbolConfigs.mockImplementationOnce(
        () =>
          new Promise((resolve, reject) => {
            finishOld = outcome === 'resolve' ? resolve : reject
          })
      )
      const oldRequest = wrapper.vm.loadSymbolConfigs()
      const records = [{ id: 2, symbol: 'ETH-USDT' }]
      symbolApi.querySymbolConfigs.mockResolvedValueOnce({ records, total: 1 })
      await wrapper.vm.loadSymbolConfigs()
      finishOld(outcome === 'resolve' ? { records: [], total: 0 } : new Error('obsolete'))
      await oldRequest
      expect(wrapper.vm.symbolList).toEqual(records)
      expect(wrapper.vm.pagination.total).toBe(1)
      expect(wrapper.vm.loadError).toBe('')
      expect(elementPlus.ElMessage.error).not.toHaveBeenCalled()
      wrapper.unmount()
    }
  )

  it('keeps loading until the latest query finishes', async () => {
    const wrapper = await mountWorkspace()
    let finishOld
    let finishLatest
    symbolApi.querySymbolConfigs
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishOld = resolve
          })
      )
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishLatest = resolve
          })
      )
    const oldRequest = wrapper.vm.loadSymbolConfigs()
    const latestRequest = wrapper.vm.loadSymbolConfigs()
    finishOld({ records: [], total: 0 })
    await oldRequest
    expect(wrapper.vm.loading).toBe(true)
    finishLatest({ records: [], total: 0 })
    await latestRequest
    expect(wrapper.vm.loading).toBe(false)
    wrapper.unmount()
  })

  it('formats exchange lists without treating objects or strings as lists', async () => {
    const wrapper = await mountWorkspace()
    expect(wrapper.vm.formatExchanges(['OKX', 'Binance'])).toBe('OKX/Binance')
    for (const value of [null, undefined, {}, 'OKX']) {
      expect(wrapper.vm.formatExchangeList(value)).toEqual([])
      expect(wrapper.vm.formatExchanges(value)).toBe('')
    }
    wrapper.unmount()
  })

  it('routes symbol config load failures through devError while preserving user error', async () => {
    const error = new Error('symbol config service unavailable')
    symbolApi.querySymbolConfigs.mockRejectedValue(error)

    const wrapper = await mountWorkspace()

    expect(wrapper.vm.symbolList).toEqual([])
    expect(wrapper.vm.loading).toBe(false)
    expect(wrapper.vm.loadError).toBe('symbol config service unavailable')
    expect(devLog.devError).toHaveBeenCalledWith('Failed to load symbol configs:', error)
    expect(elementPlus.ElMessage.error).toHaveBeenCalledWith('加载失败')
  })

  it('routes candidate and quote-currency lookup failures through devWarn', async () => {
    const candidatesError = new Error('candidate service unavailable')
    const quoteError = new Error('quote service unavailable')
    symbolApi.getSymbolCandidates.mockRejectedValue(candidatesError)
    symbolApi.getSupportedQuoteCurrencies.mockRejectedValue(quoteError)

    const wrapper = await mountWorkspace()

    expect(wrapper.vm.candidateSymbols).toEqual([])
    expect(wrapper.vm.quoteCurrencyOptions).toEqual([])
    expect(devLog.devWarn).toHaveBeenCalledWith('加载候选交易对失败:', candidatesError)
    expect(devLog.devWarn).toHaveBeenCalledWith('加载计价货币列表失败:', quoteError)
  })

  it('routes candidate pool failures through devError and clears pool rows', async () => {
    const wrapper = await mountWorkspace()
    const error = new Error('candidate pool unavailable')
    symbolApi.getSymbolCandidates.mockRejectedValue(error)

    await wrapper.vm.loadCandidatePoolForBatch()
    await flushPromises()

    expect(wrapper.vm.candidatePoolRows).toEqual([])
    expect(wrapper.vm.candidateLoading).toBe(false)
    expect(devLog.devError).toHaveBeenCalledWith('加载候选池失败:', error)
    expect(elementPlus.ElMessage.error).toHaveBeenCalledWith('候选池加载失败')
  })

  it('routes exchange catalog sync failures through devError while preserving loading cleanup', async () => {
    const wrapper = await mountWorkspace()
    const error = new Error('sync unavailable')
    symbolApi.syncAdminSymbols.mockRejectedValue(error)

    await wrapper.vm.handleSyncCatalog()
    await flushPromises()

    expect(wrapper.vm.syncLoading).toBe(false)
    expect(devLog.devError).toHaveBeenCalledWith('同步交易所目录失败:', error)
    expect(elementPlus.ElMessage.error).toHaveBeenCalledWith('sync unavailable')
  })

  it('rejects a price range whose minimum exceeds its maximum', async () => {
    const wrapper = await mountWorkspace()
    wrapper.vm.formData.minPrice = 20
    wrapper.vm.formData.maxPrice = 10
    const callback = vi.fn()

    wrapper.vm.formRules.minPrice[0].validator({}, 20, callback)

    expect(callback).toHaveBeenCalledWith(
      expect.objectContaining({
        message: '最小价格不能大于最大价格'
      })
    )
  })

  it.each(['resolve', 'reject'])('ignores a late primary query on unmount: %s', async (outcome) => {
    const wrapper = await mountWorkspace()
    const state = wrapper.vm.$.setupState
    let settle
    symbolApi.querySymbolConfigs.mockImplementationOnce(
      () =>
        new Promise((resolve, reject) => {
          settle = outcome === 'resolve' ? resolve : reject
        })
    )
    const pending = state.loadSymbolConfigs()
    wrapper.unmount()
    settle(outcome === 'resolve' ? { records: [{ id: 9 }], total: 1 } : new Error('late'))
    await pending
    expect(state.symbolList).toEqual([])
    expect(state.loading).toBe(true)
    expect(elementPlus.ElMessage.error).not.toHaveBeenCalled()
  })

  it.each(['handleDelete', 'handleBatchDelete'])(
    'does not send %s after confirmation outlives page',
    async (method) => {
      const wrapper = await mountWorkspace()
      const state = wrapper.vm.$.setupState
      state.selectedIds = [1]
      let confirm
      elementPlus.ElMessageBox.confirm.mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            confirm = resolve
          })
      )
      const pending = state[method](1)
      wrapper.unmount()
      confirm()
      await pending
      expect(symbolApi.deleteSymbolConfig).not.toHaveBeenCalled()
      expect(symbolApi.batchDeleteSymbols).not.toHaveBeenCalled()
    }
  )

  it('deletes only the selection described in the confirmation', async () => {
    const wrapper = await mountWorkspace()
    const state = wrapper.vm.$.setupState
    state.selectedIds = [1, 2]
    let confirm
    elementPlus.ElMessageBox.confirm.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          confirm = resolve
        })
    )
    const pending = state.handleBatchDelete()
    state.selectedIds = [3]
    confirm()
    await pending
    expect(symbolApi.batchDeleteSymbols).toHaveBeenCalledWith([1, 2])
    expect(state.selectedIds).toEqual([3])
    wrapper.unmount()
  })

  it('does not submit after async validation outlives the page', async () => {
    const wrapper = await mountWorkspace()
    const state = wrapper.vm.$.setupState
    let validate
    state.formRef = {
      validate: (callback) =>
        new Promise((resolve) => {
          validate = async () => {
            await callback(true)
            resolve()
          }
        })
    }
    const pending = state.handleSubmit()
    wrapper.unmount()
    await validate()
    await pending
    expect(symbolApi.addSymbolConfig).not.toHaveBeenCalled()
    expect(symbolApi.updateSymbolConfig).not.toHaveBeenCalled()
  })
})
