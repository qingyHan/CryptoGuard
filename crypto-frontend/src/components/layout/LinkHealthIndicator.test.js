import { describe, expect, it, beforeEach, afterEach, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import LinkHealthIndicator from './LinkHealthIndicator.vue'
import { useAppStore } from '@/stores'

function mountIndicator(setupStore) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const store = useAppStore()
  setupStore?.(store)
  return mount(LinkHealthIndicator, { global: { plugins: [pinia] } })
}

describe('LinkHealthIndicator', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-06-11T00:00:30Z'))
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows POLLING when websocket is disconnected but HTTP fallback is healthy', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(false)
      store.systemHealth = 'healthy'
    })
    expect(wrapper.text()).toContain('POLLING')
    expect(wrapper.find('.link-health').classes()).toContain('is-fallback')
  })

  it('shows OFFLINE only when both realtime and fallback channels are unavailable', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(false)
      store.systemHealth = 'offline'
    })
    expect(wrapper.text()).toContain('OFFLINE')
    expect(wrapper.find('.link-health').classes()).toContain('is-offline')
  })

  it('shows LIVE and 实时 when fresh data just arrived', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = new Date('2026-06-11T00:00:30Z') // staleness 0
    })
    expect(wrapper.text()).toContain('LIVE')
    expect(wrapper.text()).toContain('实时')
    expect(wrapper.find('.link-health').classes()).toContain('is-fresh')
  })

  it('shows seconds-ago and normal class for moderately old data', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = new Date('2026-06-11T00:00:18Z') // 12s ago
    })
    expect(wrapper.text()).toContain('12s 前')
    expect(wrapper.find('.link-health').classes()).toContain('is-normal')
  })

  it('flags stale when data older than 30s', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = new Date('2026-06-11T00:00:00Z') // 30s ago
    })
    expect(wrapper.find('.link-health').classes()).toContain('is-stale')
    expect(wrapper.text()).toContain('30s 前')
  })

  it('shows 等待数据 when no data yet', () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = null
    })
    expect(wrapper.text()).toContain('等待数据')
    expect(wrapper.find('.link-health').classes()).toContain('is-waiting')
  })

  it('recomputes staleness as time advances (1s tick)', async () => {
    const wrapper = mountIndicator((store) => {
      store.setWsConnected(true)
      store.lastDataUpdate = new Date('2026-06-11T00:00:29Z') // 1s ago
    })
    expect(wrapper.text()).toContain('1s 前')
    vi.advanceTimersByTime(5000) // +5s → 6s ago
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('6s 前')
  })
})
