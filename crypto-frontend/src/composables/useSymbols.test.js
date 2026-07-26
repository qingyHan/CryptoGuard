import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { useSymbols } from './useSymbols'

const preferenceApi = vi.hoisted(() => ({
  getUserSymbolPreferences: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devWarn: vi.fn()
}))

vi.mock('@/api/userPreference', () => preferenceApi)
vi.mock('@/utils/devLog', () => devLog)

const Harness = defineComponent({
  props: {
    initialSymbol: {
      type: String,
      default: 'BTC-USDT'
    },
    autoLoad: {
      type: Boolean,
      default: true
    }
  },
  setup(props) {
    return useSymbols(props.initialSymbol, props.autoLoad)
  },
  template:
    '<div><span data-test="selected">{{ selectedSymbol }}</span><span data-test="symbols">{{ symbols.join(",") }}</span><span data-test="loading">{{ loading }}</span></div>'
})

describe('useSymbols', () => {
  beforeEach(() => {
    preferenceApi.getUserSymbolPreferences.mockReset()
    devLog.devWarn.mockReset()
  })

  it('loads preferred symbols and selects the first one when the current symbol is unavailable', async () => {
    preferenceApi.getUserSymbolPreferences.mockResolvedValue({
      selectedSymbols: ['SOL-USDT', 'ETH-USDT']
    })

    const wrapper = mount(Harness, {
      props: {
        initialSymbol: 'BTC-USDT'
      }
    })

    await flushPromises()

    expect(wrapper.get('[data-test="selected"]').text()).toBe('SOL-USDT')
    expect(wrapper.get('[data-test="symbols"]').text()).toBe('SOL-USDT,ETH-USDT')
    expect(wrapper.get('[data-test="loading"]').text()).toBe('false')
  })

  it('keeps defaults, clears loading, and reports a dev warning when preference loading fails', async () => {
    const error = new Error('preference service unavailable')
    preferenceApi.getUserSymbolPreferences.mockRejectedValue(error)

    const wrapper = mount(Harness)

    await flushPromises()

    expect(wrapper.get('[data-test="selected"]').text()).toBe('BTC-USDT')
    expect(wrapper.get('[data-test="symbols"]').text()).toContain('BTC-USDT')
    expect(wrapper.get('[data-test="loading"]').text()).toBe('false')
    expect(devLog.devWarn).toHaveBeenCalledWith('加载用户交易对偏好失败，使用默认交易对:', error)
  })
})
