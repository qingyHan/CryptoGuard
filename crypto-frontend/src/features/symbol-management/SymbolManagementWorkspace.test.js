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
})
