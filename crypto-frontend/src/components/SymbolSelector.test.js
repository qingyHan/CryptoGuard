import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import SymbolSelector from './SymbolSelector.vue'

const preferenceApi = vi.hoisted(() => ({
  getUserSymbolPreferences: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devWarn: vi.fn()
}))

vi.mock('@/api/userPreference', () => preferenceApi)
vi.mock('@/utils/devLog', () => devLog)

const stubs = {
  'el-select': {
    template: '<div><slot /></div>'
  },
  'el-option': {
    props: ['label'],
    template: '<span>{{ label }}</span>'
  }
}

describe('SymbolSelector', () => {
  beforeEach(() => {
    preferenceApi.getUserSymbolPreferences.mockReset()
    devLog.devWarn.mockReset()
  })

  it('loads preferences without replacing an explicit selection outside the watchlist', async () => {
    preferenceApi.getUserSymbolPreferences.mockResolvedValue({
      selectedSymbols: ['SOL-USDT', 'ETH-USDT']
    })

    const wrapper = shallowMount(SymbolSelector, {
      props: {
        modelValue: 'BTC-USDT'
      },
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('SOL/USDT')
    expect(wrapper.text()).toContain('ETH/USDT')
    expect(wrapper.text()).toContain('BTC/USDT')
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(wrapper.emitted('symbols-loaded')).toEqual([[['SOL-USDT', 'ETH-USDT']]])
  })

  it('preserves the all-symbols filter when preferences arrive asynchronously', async () => {
    preferenceApi.getUserSymbolPreferences.mockResolvedValue({ selectedSymbols: ['SOL-USDT'] })
    const wrapper = shallowMount(SymbolSelector, {
      props: { modelValue: '', clearable: true },
      global: { stubs }
    })
    await flushPromises()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })

  it('initializes only an empty required selection from preferences', async () => {
    preferenceApi.getUserSymbolPreferences.mockResolvedValue({ selectedSymbols: ['SOL-USDT'] })
    const wrapper = shallowMount(SymbolSelector, {
      props: { modelValue: '' },
      global: { stubs }
    })
    await flushPromises()
    expect(wrapper.emitted('update:modelValue')).toEqual([['SOL-USDT']])
  })

  it('preserves the explicit all-symbols strategy option without duplicating it', async () => {
    preferenceApi.getUserSymbolPreferences.mockResolvedValue({ selectedSymbols: ['SOL-USDT'] })
    const wrapper = shallowMount(SymbolSelector, {
      props: { modelValue: '*', prependOptions: [{ label: '全部交易对', value: '*' }] },
      global: { stubs }
    })
    await flushPromises()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(wrapper.findAll('span').map((option) => option.text())).toEqual([
      '全部交易对',
      'SOL/USDT'
    ])
  })

  it('keeps default symbols and reports a dev warning when preference loading fails', async () => {
    const error = new Error('preference service unavailable')
    preferenceApi.getUserSymbolPreferences.mockRejectedValue(error)

    const wrapper = shallowMount(SymbolSelector, {
      global: { stubs }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('BTC/USDT')
    expect(wrapper.text()).toContain('ETH/USDT')
    expect(devLog.devWarn).toHaveBeenCalledWith('加载用户交易对偏好失败，使用默认交易对:', error)
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
  })
})
