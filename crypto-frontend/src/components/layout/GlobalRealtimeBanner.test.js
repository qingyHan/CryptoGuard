import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import GlobalRealtimeBanner from './GlobalRealtimeBanner.vue'
import { useAppStore } from '@/stores'

function mountBanner(setupStore) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const store = useAppStore()
  setupStore?.(store)
  return mount(GlobalRealtimeBanner, {
    global: {
      plugins: [pinia]
    }
  })
}

describe('GlobalRealtimeBanner', () => {
  it('does not describe source coverage degradation as transport latency', () => {
    const wrapper = mountBanner((store) => {
      store.setWsConnected(true)
      store.updateServiceStatus('sources', 'warning')
    })
    expect(wrapper.text()).toContain('行情源已降级')
    expect(wrapper.text()).toContain('WS ONLINE')
    expect(wrapper.text()).not.toContain('实时数据延迟')
  })
  it('hides when websocket and system health are normal', () => {
    const wrapper = mountBanner((store) => {
      store.setWsConnected(true)
      store.systemHealth = 'healthy'
    })

    expect(wrapper.find('.global-realtime-banner').exists()).toBe(false)
  })

  it('shows polling fallback state when websocket is disconnected', () => {
    const wrapper = mountBanner((store) => {
      store.setWsConnected(false)
      store.systemHealth = 'healthy'
    })

    expect(wrapper.text()).toContain('实时通道已降级')
    expect(wrapper.text()).toContain('POLLING')
  })

  it('prioritizes reconnecting state over fallback', () => {
    const wrapper = mountBanner((store) => {
      store.setWsConnected(false)
      store.setWsReconnecting(true)
    })

    expect(wrapper.classes()).toContain('reconnecting')
    expect(wrapper.text()).toContain('实时通道重连中')
    expect(wrapper.text()).toContain('RECONNECT')
  })

  it('uses the danger OFFLINE state when the system itself is unavailable', () => {
    const wrapper = mountBanner((store) => {
      store.setWsConnected(false)
      store.systemHealth = 'offline'
    })

    expect(wrapper.classes()).toContain('offline')
    expect(wrapper.text()).toContain('实时通道不可用')
    expect(wrapper.text()).toContain('OFFLINE')
    expect(wrapper.text()).not.toContain('POLLING')
  })
})
